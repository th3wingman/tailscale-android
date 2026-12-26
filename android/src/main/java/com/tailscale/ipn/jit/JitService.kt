// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.tailscale.ipn.MainActivity
import com.tailscale.ipn.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

internal const val REVIEW_ID = "com.tailscale.ipn.jit.REVIEW_ID"
private const val STATUS = "jit-listener"
private const val ALERTS = "jit-approvals"
private const val STATUS_ID = 41470
private const val ALERT_ID = 41471
private const val RENEWALS = "jit-renewal"
private const val RENEWAL_ID = 41472

internal object Alerts {
  private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)!!

  fun allowed(context: Context): Boolean {
    val manager = manager(context)
    manager.createNotificationChannel(NotificationChannel(
        ALERTS, "Access approvals", NotificationManager.IMPORTANCE_HIGH))
    return manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(ALERTS)?.importance != NotificationManager.IMPORTANCE_NONE
  }

  private fun target(context: Context, id: String? = null): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
    if (id != null) intent.putExtra(REVIEW_ID, id)
    return PendingIntent.getActivity(context, id?.hashCode() ?: 0, intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }

  private fun ensureStatusChannel(context: Context) {
    manager(context).createNotificationChannel(NotificationChannel(
        STATUS, "Approval listener", NotificationManager.IMPORTANCE_LOW))
  }

  fun statusSettings(context: Context): Intent {
    // The user can configure the status before starting the listener for the first time.
    ensureStatusChannel(context)
    return Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .putExtra(Settings.EXTRA_CHANNEL_ID, STATUS)
  }

  fun status(context: Context, connected: Boolean): Notification {
    ensureStatusChannel(context)
    return Notification.Builder(context, STATUS).setSmallIcon(R.drawable.ic_notification)
        .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(target(context))
        .setContentTitle("Access approvals")
        .setContentText(if (connected) "Listening for requests" else "Connecting…").build()
  }

  fun renewalFailure(context: Context) {
    // Independent of the approval-listener toggle/channel. Notification denial
    // must not fail renewal or interrupt a review/security prompt.
    runCatching {
      val manager = manager(context)
      manager.createNotificationChannel(NotificationChannel(
          RENEWALS, "Pairing renewal", NotificationManager.IMPORTANCE_DEFAULT))
      if (!manager.areNotificationsEnabled()) return@runCatching
      if (android.os.Build.VERSION.SDK_INT >= 33 &&
          context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
              android.content.pm.PackageManager.PERMISSION_GRANTED) return@runCatching
      manager.notify(RENEWAL_ID, Notification.Builder(context, RENEWALS)
          .setSmallIcon(R.drawable.ic_notification).setAutoCancel(true).setOnlyAlertOnce(true)
          .setVisibility(Notification.VISIBILITY_PRIVATE)
          .setContentTitle("Pairing needs attention")
          .setContentText("Could not renew access approvals. Open settings to check status.")
          .setContentIntent(target(context)).build())
    }
  }

  fun clearRenewalFailure(context: Context) {
    runCatching { manager(context).cancel(RENEWAL_ID) }
  }

  fun sync(context: Context, requests: List<JitReview>, newIds: Set<String>) {
    val manager = manager(context)
    val ids = requests.map { it.id }.toSet()
    for (notice in manager.activeNotifications) {
      if (notice.id == ALERT_ID && notice.tag !in ids) manager.cancel(notice.tag, ALERT_ID)
    }
    if (!allowed(context)) return
    for (id in newIds) {
      val notification = Notification.Builder(context, ALERTS)
          .setSmallIcon(R.drawable.ic_notification).setAutoCancel(true)
          .setVisibility(Notification.VISIBILITY_PRIVATE)
          .setContentTitle("Access request pending").setContentText("Open to review")
          .setContentIntent(target(context, id)).build()
      manager.notify(id, ALERT_ID, notification)
    }
  }
}

internal fun pairingEnded(code: Int, reason: String): Boolean =
    code == 1008 && (reason == "revoked" || reason == "expired")

class JitService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  override fun onBind(intent: Intent?) = null

  override fun onCreate() {
    super.onCreate()
    startForeground(STATUS_ID, Alerts.status(this, false))
    scope.launch {
      JitLink.ready.await()
      combine(JitLink.state.map { it.enabled to it.sessionGeneration }.distinctUntilChanged(),
          JitLink.networkChanges) { state, _ -> state }.collectLatest { (enabled, _) ->
        val session = JitLink.session
        if (!enabled || session == null || !Alerts.allowed(this@JitService)) {
          stopSelf()
        } else {
          listen(session)
        }
      }
    }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  private fun status(s: Session, connected: Boolean) {
    if (JitLink.session !== s) return
    JitLink.connected(connected)
    startForeground(STATUS_ID, Alerts.status(this, connected))
  }

  private suspend fun listen(s: Session) {
    var backoff = 1L
    while (JitLink.session === s && JitLink.state.value.enabled) {
      // An open or a hint always means sync. No event payload is a URL or a request.
      val changes = Channel<Unit>(Channel.CONFLATED)
      val started = android.os.SystemClock.elapsedRealtime()
      val callbacks = JitStreamCallbacks { action -> scope.launch { action() } }
      fun lost(category: String, ended: Boolean = false) {
        callbacks.lost {
          if (ended) JitLink.expired(s)
          else {
            JitLink.streamFailure(s, category)
            JitLink.streamDisconnected(s)
          }
        }
      }
      val socket = try {
        JitApi.listen(s, object : WebSocketListener() {
          override fun onOpen(webSocket: WebSocket, response: Response) {
            if (callbacks.active) changes.trySend(Unit)
          }
          override fun onMessage(webSocket: WebSocket, text: String) {
            if (callbacks.active && text == "changed") {
              JitLink.streamHint(s)
              changes.trySend(Unit)
            }
          }
          override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            lost("Listener unavailable", pairingEnded(code, reason))
            if (pairingEnded(code, reason)) changes.close(HttpFailure(401))
            else changes.close(JitStreamFailure("Listener unavailable"))
          }
          override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            lost("Listener unavailable", pairingEnded(code, reason))
            if (pairingEnded(code, reason)) changes.close(HttpFailure(401))
            else changes.close(JitStreamFailure("Listener unavailable"))
          }
          override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (!callbacks.active) return
            val category = diagnosticFailure(response?.let { HttpFailure(it.code) } ?: t)
            lost(category, response?.code == 401)
            if (response?.code == 401) changes.close(HttpFailure(401))
            else changes.close(JitStreamFailure(category))
          }
        })
      } catch (e: CancellationException) {
        callbacks.stop()
        changes.cancel()
        throw e
      } catch (e: Exception) {
        callbacks.stop()
        changes.cancel()
        if (e is HttpFailure && e.status == 401) {
          JitLink.expired(s)
          return
        }
        JitLink.streamFailure(s, diagnosticFailure(e))
        JitLink.streamDisconnected(s)
        JitLink.streamRetry(s)
        delay(backoff * 1000 + kotlin.random.Random.nextLong(1000))
        backoff = (backoff * 2).coerceAtMost(120L)
        continue
      }
      try {
        coroutineScope {
          // Backstop for a dropped hint on a healthy stream. Delay is cooperative:
          // no wake lock, permanent history polling, or extra background worker.
          val reconcile = launch {
            while (isActive) {
              delay(JIT_RECONCILE_MS)
              changes.trySend(Unit)
            }
          }
          try {
            for (ignored in changes) {
              if (!JitLink.sync(s)) break
              status(s, true)
              // An immediately flapping socket must not reset exponential backoff.
              if (android.os.SystemClock.elapsedRealtime() - started >= 30_000) backoff = 1L
            }
          } finally {
            reconcile.cancel()
          }
        }
      } catch (_: HttpFailure) {
        JitLink.expired(s)
        return
      } catch (e: JitStreamFailure) {
        JitLink.streamFailure(s, e.category)
      } finally {
        callbacks.stop()
        socket.cancel()
        changes.cancel()
        JitLink.streamDisconnected(s)
        status(s, false)
      }
      JitLink.streamRetry(s)
      delay(backoff * 1000 + kotlin.random.Random.nextLong(1000))
      backoff = (backoff * 2).coerceAtMost(120L)
    }
  }
}
