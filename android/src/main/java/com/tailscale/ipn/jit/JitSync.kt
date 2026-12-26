// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// Main-thread owner. One active read and at most one trailing read: a hint arriving
// during an HTTP request may describe a change newer than that request's snapshot.
internal class JitRefreshQueue(
    private val scope: CoroutineScope,
    private val running: (Boolean) -> Unit,
    private val read: suspend () -> Unit,
) {
  private var job: Job? = null
  private var pending = false
  private var generation = 0L

  fun request() {
    pending = true
    if (job?.isActive == true) return
    val expected = ++generation
    running(true)
    job = scope.launch {
      try {
        while (pending && generation == expected) {
          pending = false
          read()
        }
      } finally {
        if (generation == expected) {
          job = null
          running(false)
        }
      }
    }
  }

  fun cancel() {
    generation++
    pending = false
    job?.cancel()
    job = null
    running(false)
  }
}

internal const val HISTORY_UNVERIFIED = "History could not be verified. Refresh to retry."
internal const val HISTORY_RECHECK = "Refreshing history to verify current access."
internal const val STREAM_UNAVAILABLE = "Live updates unavailable. Refresh to check current requests."

// Main-thread owner. This timer is tied to the visible history screen, not the
// notification listener. Invalidate before the periodic read so a slow/hung read
// cannot extend the lifetime of a previously authorized snapshot past 75 seconds.
internal class JitHistoryGuard(
    private val scope: CoroutineScope,
    private val cleared: (String?) -> Unit,
    private val refresh: () -> Unit,
) {
  var visible = false
    private set
  var generation = 0L
    private set
  private var ticker: Job? = null

  fun visibilityChanged(value: Boolean) {
    visible = value
    if (!value) {
      ticker?.cancel()
      ticker = null
      invalidate(null)
      return
    }
    refresh()
    if (ticker?.isActive == true) return
    ticker = scope.launch {
      while (isActive) {
        delay(JIT_RECONCILE_MS)
        invalidate(HISTORY_RECHECK)
        refresh()
      }
    }
  }

  fun invalidate(reason: String?) {
    generation++
    cleared(if (visible) reason else null)
  }

  fun current(expected: Long) = visible && generation == expected
}

// Callback threads may enqueue loss just as a listener is intentionally replaced.
// Recheck activity on Main, not just before dispatch; signal one loss per socket.
internal class JitStreamCallbacks(private val dispatch: (() -> Unit) -> Unit) {
  private val stopped = AtomicBoolean(false)
  private val signalled = AtomicBoolean(false)
  val active: Boolean get() = !stopped.get()

  fun lost(action: () -> Unit) {
    if (!active || !signalled.compareAndSet(false, true)) return
    dispatch { if (active) action() }
  }

  fun stop() { stopped.set(true) }
}

internal class JitStreamFailure(val category: String) : java.io.IOException()

internal const val JIT_RECONCILE_MS = 75_000L
internal const val JIT_HISTORY_WINDOW = 86_400L
internal const val JIT_HISTORY_CLOCK_SKEW = 180L
internal const val JIT_HISTORY_LIMIT = 200
internal val historyStatuses = setOf("approved", "scheduled", "declined", "expired", "revoked", "cancelled")

@kotlinx.serialization.Serializable
internal data class JitHistoryResponse(val requests: List<JitHistoryEntry>, val truncated: Boolean)

internal fun JitHistoryResponse.checked(at: Long = now()): JitHistoryResponse {
  require(requests.size <= JIT_HISTORY_LIMIT)
  require(requests.map { it.id }.toSet().size == requests.size)
  requests.forEach { entry ->
    require(validId(entry.id) && entry.status in historyStatuses)
    require(entry.at >= 0 && entry.at <= Long.MAX_VALUE / 1000)
    require(entry.expires >= 0 && entry.expires <= Long.MAX_VALUE / 1000)
    // Display-only fields, never actions, challenges, links or diagnostics.
    fun safe(text: String) = text.none {
      it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() ||
          it == '\u2028' || it == '\u2029'
    }
    require(listOf(entry.workflow, entry.requester, entry.actor, entry.duration, entry.access).all(::safe))
    entry.context?.let { context ->
      require(safe(context.reason))
      require(context.notes.all { note ->
        note.actor.isNotBlank() && safe(note.actor) && note.text.isNotBlank() && safe(note.text) &&
            (!note.declined || entry.status == "declined")
      })
    }
  }
  // Keep server tie order. A window recheck also removes old entries on refresh.
  return copy(requests = requests.filter {
    it.at in (at - JIT_HISTORY_WINDOW)..(at + JIT_HISTORY_CLOCK_SKEW)
  }
      .sortedByDescending { it.at })
}

internal fun historyFailure(status: Int?): String = when (status) {
  404 -> "History is unavailable on this server. Update the server to view history."
  403 -> "History access was rejected. Check the paired device in JIT settings."
  429 -> "Too many history requests. Try again shortly."
  else -> "History unavailable. Refresh to retry."
}
