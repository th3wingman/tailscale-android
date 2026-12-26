// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JitInboxTest {
  private val row = JitReview(id = "r", version = "v1", canApprove = true)
  private val detail = row.copy(digest = "review-digest")
  private val loading = JitState(pending = listOf(row), openId = row.id, busy = true)
  private val reviewing = loading.withDetail(detail)
  private val gone = Pending(emptyList(), false)
  private val changed = Pending(listOf(row.copy(version = "v2")), false)

  private fun assertClosed(state: JitState) {
    assertNull(state.review)
    assertNull(state.openId)
    assertFalse(state.busy)
    assertEquals("This request changed or is no longer in your inbox.", state.message)
  }

  @Test
  fun disappearanceDoesNotClaimAnOutcome() {
    val next = reviewing.withInbox(gone)
    assertClosed(next)
    assertTrue(next.pending.isEmpty())
  }

  @Test
  fun unchangedRowKeepsTheDetailAndDigestEvenWhenNotificationsPause() {
    val next = reviewing.withInbox(Pending(listOf(row.copy(id = "other"), row), true))
    assertSame(detail, next.review)
    assertEquals(row.id, next.openId)
    assertTrue(next.notificationsPaused)
  }

  @Test
  fun versionOrPermissionChangeRequiresNewReview() {
    val next = reviewing.withInbox(changed)
    assertClosed(next)
    assertEquals("v2", next.pending.single().version)
    assertClosed(reviewing.withInbox(Pending(listOf(row.copy(canApprove = false)), false)))
  }

  @Test
  fun lateDetailCannotResurrectRemovedChangedOrClosedSelection() {
    for (inbox in listOf(gone, changed)) {
      val next = loading.withInbox(inbox)
      assertClosed(next)
      assertSame(next, next.withDetail(detail))
    }
    val closed = loading.withoutReview(null)
    assertSame(closed, closed.withDetail(detail))
    val switched = loading.copy(openId = "other")
    assertSame(switched, switched.withDetail(detail))
  }

  @Test
  fun firstInboxSnapshotCanOvertakeAColdNotificationDetail() {
    val cold = loading.copy(pending = emptyList())
    val newer = cold.withInbox(changed)
    assertClosed(newer.withDetail(detail))
    assertSame(detail, cold.withInbox(Pending(listOf(row), false)).withDetail(detail).review)
  }

  @Test
  fun invalidationDuringConfirmationDropsTheReviewButDoesNotCancelASentDecision() {
    val confirming = reviewing.copy(busy = true)
    assertClosed(confirming.withInbox(changed))
    val sent = confirming.copy(submitting = true)
    val response = Outcome(row.id, "pending", 1, 2)
    for (inbox in listOf(gone, changed)) {
      val hintFirst = sent.withInbox(inbox)
      assertTrue(hintFirst.busy && hintFirst.submitting)
      assertNull(hintFirst.review)
      assertNull(hintFirst.openId)
      assertNull(hintFirst.message)
      assertEquals("Decision recorded: pending (1/2)", hintFirst.recorded(response).message)
      val responseFirst = sent.recorded(response).copy(busy = false, submitting = false)
      assertEquals(responseFirst.message, responseFirst.withInbox(inbox).message)
      assertEquals(responseFirst.message, responseFirst.syncFailed("offline").message)
    }
  }

  @Test
  fun offlineIsNotAnEmptyInboxAndResumeCanReconcileIt() {
    val offline = reviewing.syncFailed("offline")
    assertTrue(offline.review!!.stale)
    assertTrue(offline.pending.single().stale)
    assertEquals(row.id, offline.openId)
    assertClosed(offline.withInbox(gone))
  }
}
