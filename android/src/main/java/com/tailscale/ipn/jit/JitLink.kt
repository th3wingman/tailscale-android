// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.tailscale.ipn.ui.localapi.Client
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** Contract v1.1: nonblank single line, 1-500 UTF-8 bytes, no control chars, no edge whitespace. */
internal fun declineNoteError(n: String): String? =
    when {
      n.isEmpty() -> "Required"
      n != n.trim() -> "No leading or trailing spaces"
      n.any { it.isISOControl() || it == '\u2028' || it == '\u2029' } -> "Single line, no control characters"
      n.toByteArray(Charsets.UTF_8).size > 500 -> "Too long (500 bytes max)"
      else -> null
    }

// One application-scoped owner; all state transitions run on Main. Neither active VPN profile
// changes nor activity recreation select a new account or create another socket.
object JitLink {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val ui = MutableStateFlow(JitState(busy = true))
  val state = ui.asStateFlow()
  internal val ready = CompletableDeferred<Unit>()
  private lateinit var app: Application
  private lateinit var prefs: SharedPreferences
  internal var session: Session? = null
    private set
  private var pairing: Pair<String, PairCode>? = null
  private var expiry: Job? = null
  private var operation: Job? = null
  private var detailJob: Job? = null
  private val syncLock = Mutex()
  private val renewalLock = Mutex()
  private var storedSession: String? = null
  private var restorationFailed = false
  private var generation = 0L
  private var lastRenewalNotice: String? = null
  private var notified = emptySet<String>()
  private var testJob: Job? = null
  private var networkJob: Job? = null
  private var lastNetwork: Network? = null
  private val networkRevision = MutableStateFlow(0L)
  internal val networkChanges = networkRevision.asStateFlow()
  private val refreshes = JitRefreshQueue(scope,
      { running -> ui.value = ui.value.copy(refreshing = running) },
      { session?.let { sync(it) } })
  private val historyRefreshes = JitRefreshQueue(scope,
      { running -> ui.value = ui.value.copy(historyLoading = running) },
      { session?.let { fetchHistory(it) } })
  private val historyGuard = JitHistoryGuard(scope,
      { reason ->
        historyRefreshes.cancel()
        ui.value = ui.value.withoutHistory().copy(historyError = reason)
      },
      { refreshHistory() })

  private fun cancelReads() {
    historyGuard.invalidate(null)
    refreshes.cancel()
    testJob?.cancel()
    testJob = null
  }

  private fun networkDiagnostics(): JitDiagnostics = JitDiagnostics(
      network = ui.value.diagnostics.network, vpn = ui.value.diagnostics.vpn)

  private fun invalidateHistory(s: Session, expected: Long? = null, reason: String = HISTORY_UNVERIFIED) {
    if (session !== s || (expected != null && historyGuard.generation != expected)) return
    historyGuard.invalidate(reason)
  }

  internal fun authenticationRejected(s: Session) {
    if (session !== s) return
    invalidateHistory(s)
    record(JitDiagnosticEvent.SYNC_FAILED, "Authentication rejected")
  }

  private fun bindObservations(s: Session) {
    s.observer = { observation ->
      scope.launch {
        if (session === s) ui.value = ui.value.copy(diagnostics = ui.value.diagnostics.observed(observation))
      }
    }
    s.failureObserver = { category ->
      scope.launch {
        if (session === s && category in jitDiagnosticErrors) {
          record(JitDiagnosticEvent.TRANSPORT_FAILED, category)
        }
      }
    }
  }

  private fun record(event: JitDiagnosticEvent, error: String? = ui.value.diagnostics.lastError) {
    ui.value = ui.value.copy(diagnostics = ui.value.diagnostics.record(event).copy(lastError = error))
  }

  private fun observeNetwork() {
    val manager = app.getSystemService(ConnectivityManager::class.java) ?: return
    fun update() {
      scope.launch {
        val active = runCatching { manager.activeNetwork }.getOrNull()
        val caps = runCatching { manager.getNetworkCapabilities(active) }.getOrNull()
        val vpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val name = when {
          active == null -> "Unavailable"
          caps == null -> "Unknown"
          caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
          caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
          caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
          vpn -> "VPN"
          else -> "Other"
        }
        val previous = ui.value.diagnostics
        if (active == lastNetwork && previous.network == name && previous.vpn == vpn) return@launch
        lastNetwork = active
        ui.value = ui.value.copy(diagnostics = previous.copy(network = name, vpn = vpn))
        record(JitDiagnosticEvent.NETWORK_CHANGED)
        session?.let { invalidateHistory(it) }
        // Debounce capability/route bursts. No reconnect on validation-only callbacks.
        networkJob?.cancel()
        networkJob = scope.launch {
          delay(1000)
          session?.let { current ->
            withContext(Dispatchers.IO) { current.networkChanged() }
            if (session !== current) return@launch
            networkRevision.value++
            refresh()
          }
        }
      }
    }
    update()
    try {
      manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = update()
        override fun onLost(network: Network) = update()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = update()
      })
    } catch (_: RuntimeException) {
      record(JitDiagnosticEvent.NETWORK_UNKNOWN)
    }
  }

  // KTX edit(commit = true) discards the result. A session must not be
  // activated until the encrypted preferences write has succeeded.
  private inline fun commitPrefs(change: SharedPreferences.Editor.() -> Unit): Boolean {
    val editor = prefs.edit()
    editor.change()
    return editor.commit()
  }

  internal fun initialize(application: Application) {
    app = application
    observeNetwork()
    scope.launch {
      try {
        restoreStored()
      } catch (_: MissingIdentity) {
        reset("Device certificate or key missing. Pair again on the matching tailnet.")
      } catch (_: Exception) {
        // Keystore, local profile service, or certificate clock errors may be
        // transient. Stay offline without destroying the encrypted enrollment.
        restorationFailed = true
        ui.value = ui.value.copy(message = "Could not restore approvals. Check device time and retry.")
      } finally {
        ui.value = ui.value.copy(busy = false)
        ready.complete(Unit)
      }
    }
  }

  private suspend fun restoreStored() {
    val expectedGeneration = generation
    val saved = withContext(Dispatchers.IO) {
      if (!::prefs.isInitialized) {
        val master = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        prefs = EncryptedSharedPreferences.create(app, "jit_mobile", master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
      }
      prefs.getString("session", null)
    }
    if (generation != expectedGeneration) return
    if (saved == null) {
      restorationFailed = false
      return
    }
    val restored = restoreSession(saved)
    ui.value = ui.value.copy(profileId = restored.profile, account = restored.auth.login,
        origin = restored.origin, authPolicy = restored.authPolicy,
        expiresAt = restored.auth.expires, renewalStatus = "Restoring paired profile…")
    if (restored.auth.expires <= now()) {
      reset("Pairing expired. Pair again.")
      return
    }
    // Schedule even when the local profile service is temporarily unavailable on
    // cold start. A definitive mismatch still ends the pairing, as on the base client.
    scheduleRenewal(restored)
    val matching: Result<Boolean> = try {
      Result.success(matches(restored.profile, restored.auth.login, restored.origin))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
    when (profileRestoreAction(matching, expectedGeneration, generation)) {
      ProfileRestoreAction.IGNORE -> return
      ProfileRestoreAction.RESET -> {
        reset("The paired profile is unavailable. Pair again.")
        return
      }
      ProfileRestoreAction.ACTIVATE -> Unit
    }
    try {
      withContext(Dispatchers.IO) { restored.client }
    } catch (e: CancellationException) {
      restored.close()
      throw e
    } catch (e: Exception) {
      if (generation != expectedGeneration) return
      throw e
    }
    if (generation != expectedGeneration) {
      restored.close()
      return
    }
    storedSession = saved
    restorationFailed = false
    activate(restored, prefs.getBoolean("enabled", false))
  }

  private suspend fun retryRestore(): Boolean = try {
    restoreStored()
    !restorationFailed
  } catch (_: MissingIdentity) {
    reset("Device certificate or key missing. Pair again on the matching tailnet.")
    true
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    restorationFailed = true
    ui.value = ui.value.copy(renewalStatus = "Paired profile unavailable. Will retry without deleting the pairing.")
    notifyRenewalFailure()
    false
  }

  private suspend fun matches(id: String, login: String, origin: String): Boolean {
    val answer = CompletableDeferred<Boolean>()
    Client(scope).profiles { result ->
      val profiles = result.getOrNull()
      if (profiles == null) {
        answer.completeExceptionally(IllegalStateException())
        return@profiles
      }
      val profile = profiles.singleOrNull { it.ID == id }
      val dns = profile?.NetworkProfile?.MagicDNSName?.trimEnd('.')
      answer.complete(profile != null && profile.UserProfile.LoginName.equals(login, true) &&
          (dns.isNullOrBlank() || URI(origin).host.substringAfter('.').equals(dns, true)))
    }
    return checkNotNull(withTimeoutOrNull(10_000) { answer.await() })
  }

  private suspend fun connectedProfile(id: String, code: PairCode): Boolean {
    val client = Client(scope)
    val current = CompletableDeferred<Boolean>()
    val running = CompletableDeferred<Boolean>()
    val suffix = URI(privateOrigin(code.origin)).host.substringAfter('.')
    client.currentProfile { result ->
      val profile = result.getOrNull()
      current.complete(profile != null && profile.ID == id &&
          profile.UserProfile.LoginName.equals(code.login, true))
    }
    client.status { result ->
      val status = result.getOrNull()
      running.complete(status?.BackendState == "Running" &&
          status.CurrentTailnet?.MagicDNSSuffix?.trimEnd('.').equals(suffix, true))
    }
    if (withTimeoutOrNull(10_000) { current.await() && running.await() } != true) return false
    val network = app.getSystemService(ConnectivityManager::class.java) ?: return false
    return network.getNetworkCapabilities(network.activeNetwork)
        ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
  }

  internal fun profileRemoved(id: String) {
    scope.launch {
      ready.await()
      if (ui.value.profileId == id || pairing?.first == id) {
        // A Keystore generation already in progress cannot be interrupted. Wait
        // before deleting both aliases so it cannot leave an orphan after reset.
        if (pairing?.first == id) operation?.cancelAndJoin()
        reset("Paired profile removed.")
      }
    }
  }

  private fun activate(s: Session, enabled: Boolean) {
    cancelReads()
    session = s
    bindObservations(s)
    pairing = null
    generation++
    ui.value = JitState(profileId = s.profile, account = s.auth.login, origin = s.origin,
        authPolicy = s.authPolicy, enabled = enabled, expiresAt = s.auth.expires,
        renewalStatus = "Automatic renewal scheduled.", sessionGeneration = generation,
        diagnostics = networkDiagnostics())
    scheduleExpiry(s)
    scheduleRenewal(s)
  }

  private fun scheduleExpiry(s: Session) {
    expiry?.cancel()
    expiry = scope.launch {
      // Recheck wall time periodically (including after a device clock change).
      while (session === s && s.auth.expires > now()) {
        delay(((s.auth.expires - now()) * 1000).coerceIn(1L, 3_600_000L))
      }
      expired(s)
    }
  }

  private fun scheduleRenewal(s: Session, replace: Boolean = false) {
    if (runCatching { JitRenewalWork.schedule(app, s, replace) }.isFailure) {
      ui.value = ui.value.copy(renewalStatus = "Could not schedule renewal. Open the app to retry.")
      notifyRenewalFailure(s)
    }
  }

  private fun notifyRenewalFailure(s: Session? = session, status: Int? = null) {
    if (status == 409) return
    val current = s ?: runCatching {
      if (::prefs.isInitialized) prefs.getString("session", null)?.let(::restoreSession) else null
    }.getOrNull()
    // Storage itself may be unavailable. In that case warn once in this process
    // without overwriting the persisted notice for the paired certificate.
    val id = current?.renewalId ?: "unknown"
    val saved = lastRenewalNotice?.takeIf { it.startsWith("$id:") } ?: runCatching {
      if (current != null && ::prefs.isInitialized) prefs.getString("renewal_notice", null) else null
    }.getOrNull()
    val next = nextRenewalNotice(current?.auth?.expires, renewalNoticePhase(saved, id), status)
    if (next == RenewalNotice.NONE) return
    // Remember before posting, so dismissing the notice doesn't re-alert on every
    // retry. Persist the public fingerprint/phase to retain this across restarts.
    lastRenewalNotice = "$id:${next.name}"
    if (current != null && ::prefs.isInitialized) runCatching {
      commitPrefs { putString("renewal_notice", lastRenewalNotice) }
    }
    Alerts.renewalFailure(app)
  }

  internal suspend fun renew(expectedId: String): RenewalResult {
    ready.await()
    return renewalLock.withLock {
      if (session == null && restorationFailed && !retryRestore()) {
        return@withLock RenewalResult.RETRY
      }
      val s = session ?: return@withLock RenewalResult.COMPLETE
      if (s.renewalId != expectedId) return@withLock RenewalResult.COMPLETE
      if (s.auth.expires <= now()) {
        expired(s)
        return@withLock RenewalResult.COMPLETE
      }
      if (!renewalDue(s.auth.expires)) {
        // Work may run early after a wall-clock correction. Do not drop the timer.
        scheduleRenewal(s, replace = true)
        return@withLock RenewalResult.COMPLETE
      }
      ui.value = ui.value.copy(renewalStatus = "Renewing pairing…")
      var candidate: Session? = null
      try {
        val result = JitApi.renew(s)
        val replacement = withContext(Dispatchers.IO) {
          renewedSession(s, result).also { candidate = it; it.client }
        }
        // Never cancel a security prompt, in-flight decision, or detail fetch for
        // a background rotation. A retry with the previous leaf is idempotent.
        checkNotNull(withTimeoutOrNull(60_000) { ui.first { !it.busy } })
        if (session !== s) return@withLock RenewalResult.COMPLETE
        check(s.auth.expires > now())
        val expected = checkNotNull(storedSession)
        val record = replacement.persisted()
        check(commitMatchingSession(expected, record,
            { prefs.getString("session", null) },
            { value -> commitPrefs { putString("session", value) } }))
        // No suspension between durable compare-and-commit and activation. Local
        // deletion and all other session transitions are serialized on Main.
        storedSession = record
        cancelReads()
        session = replacement
        bindObservations(replacement)
        candidate = null
        generation++
        ui.value = ui.value.withRenewedSession(replacement, generation).withoutHistory()
            .copy(diagnostics = networkDiagnostics())
        refresh()
        scheduleExpiry(replacement)
        s.close()
        Alerts.clearRenewalFailure(app)
        scheduleRenewal(replacement)
        runCatching { JitRenewalWork.retire(app, s) }
        RenewalResult.COMPLETE
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (session !== s) return@withLock RenewalResult.COMPLETE
        // All API/TLS/network/storage failures preserve the old enrollment. A
        // 401/403 is NOT permission to re-enroll or weaken the decision policy.
        val status = (e as? HttpFailure)?.status
        if (status == 401 || status == 403) authenticationRejected(s)
        else if (e is java.io.IOException && e !is HttpFailure) invalidateHistory(s)
        ui.value = ui.value.renewalFailed(status)
        // A clock-ahead 409 is not a genuine failure: retry quietly with backoff.
        notifyRenewalFailure(s, status)
        RenewalResult.RETRY
      } finally {
        candidate?.close()
      }
    }
  }

  internal fun expired(s: Session) {
    if (session === s) reset("Pairing expired or revoked. Pair again.")
  }

  private fun reset(message: String?) {
    cancelReads()
    networkJob?.cancel()
    generation++
    storedSession = null
    restorationFailed = false
    lastRenewalNotice = null
    runCatching { JitRenewalWork.cancel(app) }
    Alerts.clearRenewalFailure(app)
    session?.close()
    session = null
    pairing = null
    operation?.cancel()
    detailJob?.cancel()
    expiry?.cancel()
    ui.value = JitState(message = message, diagnostics = networkDiagnostics())
    app.stopService(Intent(app, JitService::class.java))
    notified = emptySet()
    Alerts.sync(app, emptyList(), emptySet())
    val removed = runCatching {
      ::prefs.isInitialized && commitPrefs {
        remove("session").remove("enabled").remove("renewal_notice")
      }
    }.getOrDefault(false)
    val keysRemoved = runCatching { JitKeys.clear() }.isSuccess
    if (!removed && !keysRemoved) {
      ui.value = ui.value.copy(message = "Could not confirm durable unpairing. Revoke this device in JIT settings before restarting.")
    }
  }

  fun unpair() {
    scope.launch {
      // Never let a suspended restore reactivate a session after local deletion.
      ready.await()
      reset("Unpaired locally. Revoke the device in JIT settings.")
    }
  }

  fun pair(profileId: String, qr: String) {
    if (ui.value.busy || session != null || restorationFailed) return
    cancelPair()
    try {
      require(::prefs.isInitialized && profileId.isNotBlank() && qr.length <= 4096)
      val code = Json.decodeFromString<PairCode>(qr)
      code.validate()
      pairing = profileId to code
      ui.value = JitState(pairPreview = listOf(code.login, code.instance,
          "Pair: " + privateOrigin(code.origin), "Approvals: " + code.origin,
          "Pairing and each decision require ${code.authPolicy.description}.").joinToString("\n"))
    } catch (_: Exception) {
      ui.value = JitState(message = "Invalid or expired pairing code. Get a new code.")
    }
  }

  fun cancelPair() {
    if (session != null || ui.value.busy) return
    operation?.cancel()
    pairing = null
    ui.value = JitState()
  }

  fun confirmPair(activity: Activity) {
    val pending = pairing ?: return
    if (ui.value.busy) return
    val (profile, code) = pending
    if (!JitKeys.supported(activity, code.authPolicy)) {
      cancelPair()
      ui.value = JitState(message = "Pairing requires Android 11+, a secure screen lock and ${code.authPolicy.description}.")
      return
    }
    ui.value = ui.value.copy(busy = true, message = null, pairPreview = null)
    operation = scope.launch {
      var stage = "checking the pairing code"
      try {
        code.validate()
        stage = "checking the selected profile"
        if (!matches(profile, code.login, code.origin) || !connectedProfile(profile, code)) {
          ui.value = ui.value.copy(message = "Connect Tailscale to the matching profile and scan again.")
          return@launch
        }
        stage = "creating the Android Keystore key"
        val key = JitKeys.generate(code.authPolicy)
        val transport = JitKeys.generateTransport()
        val input = code.enrollmentInput(key, transport)
        val transportProof = JitKeys.transportProof(input)
        stage = "confirming the pairing signature"
        val proof = JitKeys.sign(activity, code.authPolicy, "Pair for access approvals", input)
        // The user may have switched profiles during the system prompt.
        if (!connectedProfile(profile, code)) {
          ui.value = ui.value.copy(message = "Reconnect the matching Tailscale profile and scan again.")
          return@launch
        }
        stage = "contacting the private enrollment server"
        val auth = JitApi.enroll(code, key, proof, transport, transportProof)
        stage = "checking the device certificate"
        val s = withContext(Dispatchers.IO) {
          Session(profile, code.origin, auth, code.authPolicy).also { it.client }
        }
        if (pairing !== pending) {
          s.close()
          return@launch
        }
        stage = "saving the enrollment in secure storage"
        val record = s.persisted()
        if (!commitPrefs { putString("session", record).putBoolean("enabled", false) }) {
          commitPrefs { remove("session").remove("enabled") }
          s.close()
          throw java.io.IOException()
        }
        storedSession = record
        activate(s, false)
        refresh()
      } catch (e: CancellationException) {
        throw e
      } catch (_: PromptCancelled) {
        ui.value = ui.value.copy(message = "Pairing canceled.")
      } catch (e: Exception) {
        // Never display exception messages: network and serialization errors can contain secrets.
        val message = when {
          code.expires <= now() -> "Pairing code expired. Get a new code."
          e is HttpFailure -> "Enrollment rejected (HTTP ${e.status}). Get a new code and retry."
          e is java.net.UnknownHostException -> "Cannot resolve private JIT. Check Tailscale and MagicDNS."
          e is javax.net.ssl.SSLException -> "Cannot verify a secure connection to the enrollment server."
          e is java.net.ConnectException || e is java.io.InterruptedIOException ->
              "Cannot reach private JIT. Connect Tailscale to the matching profile and retry."
          else -> "Pairing failed while $stage (${e.javaClass.simpleName})."
        }
        ui.value = ui.value.copy(message = message)
      } finally {
        if (pairing === pending) {
          runCatching { JitKeys.clear() }
          pairing = null
          ui.value = ui.value.copy(busy = false)
        }
      }
    }
  }

  internal fun onResume() {
    scope.launch {
      ready.await()
      if (session == null && restorationFailed) renewalLock.withLock { retryRestore() }
      if (ui.value.enabled) setEnabled(true)
      session?.let { scheduleRenewal(it) }
      // A decision on another device may have landed while the app was offline.
      refresh()
    }
  }

  fun setEnabled(enabled: Boolean) {
    if (session == null) return
    var message: String? = null
    if (enabled) {
      try {
        if (!Alerts.allowed(app)) message = "Allow approval notifications in Android settings."
        else app.startForegroundService(Intent(app, JitService::class.java))
      } catch (_: RuntimeException) {
        message = "Android blocked the listener. Enable again with the app open."
      }
    }
    val active = enabled && message == null
    if (!active) {
      app.stopService(Intent(app, JitService::class.java))
      notified = emptySet()
      Alerts.sync(app, emptyList(), emptySet())
    }
    prefs.edit().putBoolean("enabled", active).apply()
    ui.value = ui.value.copy(enabled = active, connected = active && ui.value.connected,
        message = if (enabled && active && ui.value.enabled) ui.value.message else message)
        .let { if (active) it else it.withoutListenerError() }
  }

  internal fun connected(value: Boolean) {
    val connected = value && ui.value.enabled
    if (ui.value.connected == connected) return
    ui.value = ui.value.copy(connected = connected)
    record(if (connected) JitDiagnosticEvent.STREAM_CONNECTED else JitDiagnosticEvent.STREAM_DISCONNECTED)
    Log.i("JitLink", if (connected) "Approval listener connected" else "Approval listener disconnected")
  }

  internal fun streamHint(s: Session) {
    scope.launch {
      if (session !== s) return@launch
      ui.value = ui.value.copy(diagnostics = ui.value.diagnostics.copy(lastEventAt = now()))
      record(JitDiagnosticEvent.CHANGE_HINT)
    }
  }

  // Called on Main by the active listener, not by a delayed socket callback.
  internal fun streamFailure(s: Session, category: String) {
    if (session !== s || !ui.value.enabled || category !in jitDiagnosticErrors) return
    record(JitDiagnosticEvent.TRANSPORT_FAILED, category)
  }

  internal fun streamDisconnected(s: Session) {
    if (session !== s || !ui.value.enabled) return
    invalidateHistory(s)
    connected(false)
    ui.value = ui.value.listenerUnavailable()
  }

  internal fun streamRetry(s: Session) {
    if (session !== s) return
    ui.value = ui.value.copy(diagnostics = ui.value.diagnostics.copy(
        retries = (ui.value.diagnostics.retries + 1).coerceAtMost(9999)))
    record(JitDiagnosticEvent.STREAM_RETRY, ui.value.diagnostics.lastError ?: "Listener unavailable")
  }

  internal suspend fun sync(s: Session): Boolean = syncLock.withLock {
    if (session !== s) return@withLock false
    try {
      val inbox = JitApi.list(s)
      if (session !== s) return@withLock false
      val previous = ui.value
      val next = previous.inboxSynchronized(inbox, now())
      val obsolete = previous.openId?.takeIf { next.openId == null }
      ui.value = next
      record(JitDiagnosticEvent.SYNC_OK)
      if (obsolete != null) cancelReviewWork()
      if (inbox.paused) {
        Alerts.sync(app, emptyList(), emptySet())
        notified = emptySet()
      } else if (ui.value.enabled) {
        val requests = next.approvalRows
        val ids = requests.map { it.id }.toSet()
        // A changed version can retain the same id. Withdraw the old alert
        // without immediately alerting again for that same request.
        val newIds = ids.filterTo(mutableSetOf()) { it != obsolete && it !in notified }
        Alerts.sync(app, requests.filterNot { it.id == obsolete }, newIds)
        notified = ids
      }
      if (historyGuard.visible) refreshHistory()
      true
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (session === s) {
        if (e is HttpFailure && e.status == 401) expired(s)
        else {
          val message = if (e is javax.net.ssl.SSLException)
              "Secure connection failed. Check the device in JIT settings; if revoked, unpair and pair again."
          else "Inbox unavailable. Refresh to retry."
          val previousError = ui.value.syncError
          ui.value = ui.value.syncFailed(message)
          invalidateHistory(s)
          record(JitDiagnosticEvent.SYNC_FAILED, diagnosticFailure(e))
          if (previousError == null) Log.w("JitLink", "Approval synchronization unavailable")
        }
      }
      false
    }
  }

  fun refresh() {
    if (session != null) refreshes.request()
  }

  fun historyVisible(visible: Boolean) = historyGuard.visibilityChanged(visible)

  fun refreshHistory() {
    if (historyGuard.visible && session != null) historyRefreshes.request()
  }

  private suspend fun fetchHistory(s: Session) {
    val expected = historyGuard.generation
    if (!historyGuard.current(expected) || session !== s) return
    ui.value = ui.value.copy(historyError = null)
    try {
      val result = JitApi.history(s)
      if (!historyGuard.current(expected) || session !== s) return
      ui.value = ui.value.copy(history = result.requests, historyTruncated = result.truncated,
          historyError = null)
      record(JitDiagnosticEvent.HISTORY_OK)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (!historyGuard.current(expected) || session !== s) return
      if (e is HttpFailure && e.status == 401) expired(s)
      else {
        invalidateHistory(s, expected, historyFailure((e as? HttpFailure)?.status))
        record(JitDiagnosticEvent.HISTORY_FAILED, diagnosticFailure(e))
      }
    }
  }

  fun testConnection() {
    val s = session ?: return
    if (testJob?.isActive == true) return
    ui.value = ui.value.copy(diagnostics = ui.value.diagnostics.copy(testing = true, testResult = null))
    testJob = scope.launch {
      try {
        JitApi.testConnection(s)
        if (session !== s) return@launch
        ui.value = ui.value.copy(diagnostics = ui.value.diagnostics.copy(testResult = "Connection successful."))
        record(JitDiagnosticEvent.TEST_OK)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (session !== s) return@launch
        if (e is HttpFailure && e.status == 401) expired(s)
        else {
          invalidateHistory(s)
          ui.value = ui.value.copy(diagnostics = ui.value.diagnostics.copy(
              testResult = "Connection test failed. Refresh to retry."))
          record(JitDiagnosticEvent.TEST_FAILED, diagnosticFailure(e))
        }
      } finally {
        if (session === s) ui.value = ui.value.copy(diagnostics = ui.value.diagnostics.copy(testing = false))
      }
    }
  }

  fun exportDiagnostics(): String = diagnosticsText(ui.value)

  internal fun handleIntent(intent: Intent) {
    val id = intent.getStringExtra(REVIEW_ID) ?: return
    intent.removeExtra(REVIEW_ID)
    if (!validId(id)) return
    scope.launch {
      ready.await()
      if (!ui.value.busy) loadDetail(id)
    }
  }

  fun open(id: String) {
    // Ignore a delayed tap on a row removed by an intervening sync.
    if (ui.value.pending.none { it.id == id } && ui.value.review?.id != id) return
    loadDetail(id)
  }

  private fun loadDetail(id: String) {
    val s = session ?: return
    if (operation?.isActive == true || !validId(id)) return
    detailJob?.cancel()
    ui.value = ui.value.copy(openId = id, busy = true, review = null, message = null)
    detailJob = scope.launch {
      try {
        val review = JitApi.detail(s, id).first
        if (!isActive || session !== s || ui.value.openId != id) return@launch
        ui.value = ui.value.withDetail(review)
        if (ui.value.openId == null) refresh()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (!isActive || session !== s || ui.value.openId != id) return@launch
        if (e is HttpFailure && e.status == 401) expired(s)
        else {
          invalidateHistory(s)
          ui.value = ui.value.withoutReview("Request unavailable. Refresh the inbox.")
          if (e is HttpFailure && e.status == 404) refresh()
        }
      }
    }
  }

  private fun cancelReviewWork() {
    detailJob?.cancel()
    // A hint can race our own POST. Once dispatched, let its authoritative
    // response finish; before that point, cancel revalidation or the prompt.
    if (!ui.value.submitting) operation?.cancel()
  }

  fun closeReview() {
    if (ui.value.openId == null) return
    ui.value = ui.value.withoutReview(null)
    cancelReviewWork()
  }

  fun decide(activity: Activity, review: JitReview, approve: Boolean, note: String = "") =
      act(activity, review, if (approve) DecisionAction.APPROVE else DecisionAction.DECLINE, note)

  fun cancel(activity: Activity, review: JitReview) =
      act(activity, review, DecisionAction.CANCEL, "")

  private fun act(activity: Activity, review: JitReview, action: DecisionAction, note: String) {
    val s = session ?: return
    if (ui.value.busy || ui.value.review != review || !action.allowed(review)) return
    if (action == DecisionAction.DECLINE && declineNoteError(note) != null) {
      ui.value = ui.value.copy(message = "Enter a single-line decline reason (1–500 bytes, no padding).")
      return
    }
    ui.value = ui.value.copy(busy = true, message = null)
    operation = scope.launch {
      try {
        // Re-read before prompting; even a vote change requires a new explicit review.
        val (fresh, challenges) = JitApi.detail(s, review.id)
        if (ui.value.review != review) return@launch
        if (fresh != review) {
          ui.value = ui.value.copy(review = fresh, message = "Request changed. Review again.")
          return@launch
        }
        val c = challenges.single { it.action == action.wire }
        val input = action.input(s, review, c, note)
        val signature = JitKeys.sign(activity, s.authPolicy, action.prompt, input)
        if (ui.value.review != review || session !== s) return@launch
        require(c.expires > now())
        ui.value = ui.value.copy(submitting = true)
        val result = JitApi.submit(s, review.id, action, c, signature, note)
        if (session === s) {
          ui.value = ui.value.recorded(result)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: PromptCancelled) {
        if (isActive && session === s) ui.value = ui.value.copy(message = "Authentication canceled. Nothing sent.")
      } catch (_: KeyUnavailable) {
        if (!isActive || session !== s) return@launch
        ui.value = ui.value.copy(message = "Signing unavailable. Check your screen lock and authentication settings or unpair and pair again.")
      } catch (e: Exception) {
        if (!isActive) return@launch
        if (e is HttpFailure && e.status == 401) expired(s)
        else if (session === s) {
          invalidateHistory(s)
          val message = when ((e as? HttpFailure)?.status) {
            403 -> "Decision rejected. Check permissions or pair again."
            404, 409 -> "Request changed, expired or already handled. Refresh to review."
            429 -> "Too many requests. Try later."
            else -> if (ui.value.submitting) "Outcome unknown. Check the inbox before acting again."
                    else "Could not verify current request. Reopen to try again."
          }
          ui.value = ui.value.copy(review = ui.value.review?.copy(stale = true), message = message)
        }
      } finally {
        if (isActive && session === s) {
          val submitted = ui.value.submitting
          ui.value = ui.value.copy(busy = false, submitting = false)
          if (submitted) refresh()
        }
      }
    }
  }
}
