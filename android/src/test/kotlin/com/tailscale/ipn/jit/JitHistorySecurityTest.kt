// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class JitHistorySecurityTest {
  private val row = JitHistoryEntry("r", "Workflow", "Requester", "approved", "Actor",
      1_800_000_000L, "1h", 0, "Resource")

  private inner class VisibleHistory(scope: CoroutineScope, enabled: Boolean = false) {
    var state = JitState(profileId = "paired-profile", enabled = enabled)
    var reads = 0
    var read: suspend () -> List<JitHistoryEntry> = { listOf(row) }
    val queue: JitRefreshQueue = JitRefreshQueue(scope, { state = state.copy(historyLoading = it) }) {
      val expected = guard.generation
      reads++
      val result = read()
      if (guard.current(expected)) state = state.copy(history = result, historyError = null)
    }
    val guard: JitHistoryGuard by lazy {
      JitHistoryGuard(scope,
          { reason -> queue.cancel(); state = state.withoutHistory().copy(historyError = reason) },
          { queue.request() })
    }
  }

  @Test
  fun visibleHistoryReconcilesWithinSeventyFiveSecondsWithListenerOff() = runTest {
    val h = VisibleHistory(this)
    h.guard.visibilityChanged(true)
    runCurrent()
    assertFalse(h.state.enabled)
    assertEquals(listOf(row), h.state.history)
    assertEquals(1, h.reads)
    advanceTimeBy(JIT_RECONCILE_MS - 1)
    runCurrent()
    assertEquals(1, h.reads)
    advanceTimeBy(1)
    runCurrent()
    assertEquals(2, h.reads)
    h.guard.visibilityChanged(false)
  }

  @Test
  fun deadlineClearsOldAuthorizationBeforeASlowPeriodicReadCompletes() = runTest {
    val h = VisibleHistory(this)
    h.guard.visibilityChanged(true)
    runCurrent()
    val blocked = CompletableDeferred<List<JitHistoryEntry>>()
    h.read = { blocked.await() }
    advanceTimeBy(JIT_RECONCILE_MS)
    runCurrent()
    assertEquals(2, h.reads)
    assertTrue(h.state.history.isEmpty())
    assertEquals(HISTORY_RECHECK, h.state.historyError)
    assertTrue(h.state.historyLoading)
    h.guard.visibilityChanged(false)
  }

  @Test
  fun hidingCancelsTimerAndClearsWithoutFurtherReads() = runTest {
    val h = VisibleHistory(this)
    h.guard.visibilityChanged(true)
    runCurrent()
    h.guard.visibilityChanged(false)
    advanceTimeBy(JIT_RECONCILE_MS * 3)
    runCurrent()
    assertEquals(1, h.reads)
    assertTrue(h.state.history.isEmpty())
    assertNull(h.state.historyError)
    assertFalse(h.state.historyLoading)
  }

  @Test
  fun repeatedVisibleCallsDoNotMultiplyPeriodicPollers() = runTest {
    val h = VisibleHistory(this)
    repeat(10) { h.guard.visibilityChanged(true) }
    runCurrent()
    val initial = h.reads
    advanceTimeBy(JIT_RECONCILE_MS)
    runCurrent()
    assertEquals(initial + 1, h.reads)
    h.guard.visibilityChanged(false)
  }

  @Test
  fun tlsAndNullResponseConnectionLossClearHistoryButPreservePairingAndDecision() = runTest {
    val h = VisibleHistory(this, enabled = true)
    h.guard.visibilityChanged(true)
    runCurrent()
    val review = JitReview(id = "active", digest = "synthetic", canApprove = true)
    h.state = h.state.copy(review = review, openId = review.id, busy = true, submitting = true)
    for (failure in listOf(SSLException("synthetic-only"), IOException("synthetic-only"))) {
      assertTrue(diagnosticFailure(failure) in jitDiagnosticErrors)
      h.guard.invalidate(HISTORY_UNVERIFIED)
      h.state = h.state.listenerUnavailable()
      assertTrue(h.state.history.isEmpty())
      assertEquals(HISTORY_UNVERIFIED, h.state.historyError)
      assertEquals("paired-profile", h.state.profileId)
      assertTrue(h.state.enabled)
      assertTrue(h.state.busy && h.state.submitting)
      assertSame(review, h.state.review)
      assertEquals(JitAuthPolicy.BIOMETRIC, h.state.authPolicy)
    }
    h.guard.visibilityChanged(false)
  }

  @Test
  fun failureCancelsHistoryGenerationAndLateReadCannotResurrectIt() = runTest {
    val h = VisibleHistory(this)
    val blocked = CompletableDeferred<List<JitHistoryEntry>>()
    // Simulate a response that ignores cancellation until after the network finishes.
    h.read = { withContext(NonCancellable) { blocked.await() } }
    h.guard.visibilityChanged(true)
    runCurrent()
    val oldGeneration = h.guard.generation
    assertTrue(h.state.historyLoading)
    h.guard.invalidate(HISTORY_UNVERIFIED)
    assertFalse(h.guard.current(oldGeneration))
    assertFalse(h.state.historyLoading)
    blocked.complete(listOf(row))
    runCurrent()
    assertTrue(h.state.history.isEmpty())
    assertEquals(HISTORY_UNVERIFIED, h.state.historyError)
    h.guard.visibilityChanged(false)
  }

  @Test
  fun failedGenerationCanRetryAndSuccessfulReadClearsSafeError() = runTest {
    val h = VisibleHistory(this)
    h.guard.visibilityChanged(true)
    runCurrent()
    h.guard.invalidate(HISTORY_UNVERIFIED)
    h.queue.request()
    runCurrent()
    assertEquals(listOf(row), h.state.history)
    assertNull(h.state.historyError)
    assertFalse(h.state.historyLoading)
    h.guard.visibilityChanged(false)
  }

  @Test
  fun queuedOldSocketFailureIsIgnoredAfterListenerReplacement() {
    val dispatched = mutableListOf<() -> Unit>()
    var invalidations = 0
    val callbacks = JitStreamCallbacks { dispatched.add(it) }
    callbacks.lost { invalidations++ }
    callbacks.stop()
    dispatched.forEach { it() }
    callbacks.lost { invalidations++ }
    assertEquals(0, invalidations)
  }

  @Test
  fun liveSocketLossIsDeliveredOnceEvenIfCloseAndFailureBothArrive() {
    val dispatched = mutableListOf<() -> Unit>()
    var invalidations = 0
    val callbacks = JitStreamCallbacks { dispatched.add(it) }
    callbacks.lost { invalidations++ }
    callbacks.lost { invalidations++ }
    dispatched.forEach { it() }
    assertEquals(1, invalidations)
    callbacks.stop()
  }

  @Test
  fun disablingListenerClearsOnlyItsOwnErrorAndIgnoresLateDisconnect() {
    val failed = JitState(enabled = true).listenerUnavailable()
    assertEquals(STREAM_UNAVAILABLE, failed.syncError)
    assertEquals(STREAM_UNAVAILABLE, failed.message)
    val disabled = failed.copy(enabled = false).withoutListenerError()
    assertNull(disabled.syncError)
    assertNull(disabled.message)
    assertSame(disabled, disabled.listenerUnavailable())
    val manualFailure = disabled.syncFailed("Inbox unavailable. Refresh to retry.")
    assertEquals(manualFailure, manualFailure.withoutListenerError())
  }

  @Test
  fun successfulSyncClearsUpdatedSyncErrorButKeepsDecisionOutcome() {
    val failed = JitState().syncFailed("first failure").syncFailed("second failure")
    assertEquals("second failure", failed.message)
    val recovered = failed.inboxSynchronized(Pending(emptyList(), false), 1_800_000_001L)
    assertNull(recovered.syncError)
    assertNull(recovered.message)
    assertEquals(1_800_000_001L, recovered.lastSyncAt)
    val outcome = failed.copy(message = "Decision recorded: approved (1/1)")
        .inboxSynchronized(Pending(emptyList(), false), 1_800_000_001L)
    assertEquals("Decision recorded: approved (1/1)", outcome.message)
  }
}
