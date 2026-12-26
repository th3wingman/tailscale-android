// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class JitSyncTest {
  @Test
  fun repeatedRefreshesCoalesceAndHintDuringReadGetsOneTrailingRead() = runTest {
    var calls = 0
    val firstRead = CompletableDeferred<Unit>()
    val secondRead = CompletableDeferred<Unit>()
    val visibility = mutableListOf<Boolean>()
    val queue = JitRefreshQueue(this, { visibility.add(it) }) {
      calls++
      if (calls == 1) firstRead.await() else secondRead.await()
    }
    queue.request()
    runCurrent()
    assertEquals(1, calls)
    repeat(100) { queue.request() }
    runCurrent()
    assertEquals(1, calls)
    assertEquals(listOf(true), visibility)
    firstRead.complete(Unit)
    runCurrent()
    assertEquals(2, calls)
    secondRead.complete(Unit)
    advanceUntilIdle()
    assertEquals(2, calls)
    assertEquals(listOf(true, false), visibility)
  }

  @Test
  fun hidingOrSessionResetCancelsReadAndQueuedFollowup() = runTest {
    var calls = 0
    var loading = false
    val gate = CompletableDeferred<Unit>()
    val queue = JitRefreshQueue(this, { loading = it }) {
      calls++
      gate.await()
    }
    queue.request()
    runCurrent()
    assertTrue(loading)
    queue.request()
    queue.cancel()
    assertFalse(loading)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(1, calls)
    assertFalse(loading)
  }

  @Test
  fun aNewSessionCanRefreshWithoutAnOldFinallyClearingItsSpinner() = runTest {
    var calls = 0
    var loading = false
    val old = CompletableDeferred<Unit>()
    val replacement = CompletableDeferred<Unit>()
    val queue = JitRefreshQueue(this, { loading = it }) {
      calls++
      if (calls == 1) old.await() else replacement.await()
    }
    queue.request()
    runCurrent()
    queue.cancel()
    queue.request()
    runCurrent()
    assertTrue(loading)
    assertEquals(2, calls)
    replacement.complete(Unit)
    advanceUntilIdle()
    assertFalse(loading)
  }

  @Test
  fun reconciliationBackstopFitsContractWithoutWakeLocks() {
    assertTrue(JIT_RECONCILE_MS in 60_000L..120_000L)
  }
}
