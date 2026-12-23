// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
  private var notified = emptySet<String>()

  internal fun initialize(application: Application) {
    app = application
    scope.launch {
      try {
        val restored = withContext(Dispatchers.IO) {
          val master = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
          prefs = EncryptedSharedPreferences.create(app, "jit_mobile", master,
              EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
              EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
          prefs.getString("session", null)?.let(::restoreSession)
        }
        if (restored != null) {
          ui.value = JitState(profileId = restored.profile, account = restored.auth.login,
              authPolicy = restored.authPolicy, busy = true)
          if (restored.auth.expires <= now()) {
            reset("Pairing expired. Pair again.")
          } else if (matches(restored.profile, restored.auth.login, restored.origin)) {
            withContext(Dispatchers.IO) { restored.client }
            activate(restored, prefs.getBoolean("enabled", false))
          } else {
            reset("The paired profile is unavailable. Pair again.")
          }
        }
      } catch (_: MissingIdentity) {
        reset("Device certificate or key missing. Pair again on the matching tailnet.")
      } catch (_: Exception) {
        // Keystore, local profile service, or certificate clock errors may be
        // transient. Stay offline without destroying the encrypted enrollment.
        ui.value = ui.value.copy(message = "Could not restore approvals. Check device time and restart to retry.")
      } finally {
        ui.value = ui.value.copy(busy = false)
        ready.complete(Unit)
      }
    }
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
    session = s
    pairing = null
    ui.value = JitState(profileId = s.profile, account = s.auth.login, origin = s.origin,
        authPolicy = s.authPolicy, enabled = enabled)
    expiry?.cancel()
    expiry = scope.launch {
      delay(((s.auth.expires - now()) * 1000).coerceAtLeast(1L))
      expired(s)
    }
  }

  internal fun expired(s: Session) {
    if (session === s) reset("Pairing expired or revoked. Pair again.")
  }

  private fun reset(message: String?) {
    session?.close()
    session = null
    pairing = null
    operation?.cancel()
    detailJob?.cancel()
    expiry?.cancel()
    ui.value = JitState(message = message)
    app.stopService(Intent(app, JitService::class.java))
    notified = emptySet()
    Alerts.sync(app, emptyList(), emptySet())
    if (::prefs.isInitialized) prefs.edit().remove("session").remove("enabled").apply()
    runCatching { JitKeys.clear() }
  }

  fun unpair() {
    scope.launch {
      // Never let a suspended restore reactivate a session after local deletion.
      ready.await()
      reset("Unpaired locally. Revoke the device in JIT settings.")
    }
  }

  fun pair(profileId: String, qr: String) {
    if (ui.value.busy || session != null) return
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
        if (pairing !== pending) return@launch
        stage = "saving the enrollment in secure storage"
        prefs.edit().putString("session", s.persisted()).putBoolean("enabled", false).apply()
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
      if (ui.value.enabled) setEnabled(true)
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
  }

  internal fun connected(value: Boolean) {
    ui.value = ui.value.copy(connected = value && ui.value.enabled)
  }

  internal suspend fun sync(s: Session): Boolean = syncLock.withLock {
    if (session !== s) return@withLock false
    try {
      val inbox = JitApi.list(s)
      if (session !== s) return@withLock false
      val previous = ui.value
      val next = previous.withInbox(inbox)
      val obsolete = previous.openId?.takeIf { next.openId == null }
      ui.value = next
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
          ui.value = ui.value.syncFailed(message)
        }
      }
      false
    }
  }

  fun refresh() {
    val s = session ?: return
    scope.launch { sync(s) }
  }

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
