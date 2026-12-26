// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JitCancelTest {
  private val session = Session("p", "https://jit.example.ts.net:8443",
      Enrollment("instance", "user", "enrollment", "", 4102444800L, ""))
  private val own = JitReview(id = "request", status = "pending", canCancel = true,
      version = "v1", digest = "digest")
  private val challenge = Challenge("cancel", "nonce", 4102444800L)
  private val cancel = DecisionAction.CANCEL

  @Test
  fun cancellationIsExplicitAndNeverImpliesApprovalOrDecline() {
    assertTrue(cancel.allowed(own))
    assertFalse(DecisionAction.APPROVE.allowed(own))
    assertFalse(DecisionAction.DECLINE.allowed(own))
    assertTrue(DecisionAction.APPROVE.allowed(own.copy(canApprove = true)))
    val other = own.copy(canCancel = false, canDecline = true)
    assertTrue(DecisionAction.DECLINE.allowed(other))
    for (row in listOf(other, own.copy(canCancel = false), own.copy(stale = true),
        own.copy(status = "approved"), own.copy(canDecline = true), own.copy(digest = ""))) {
      assertFalse(cancel.allowed(row))
    }
  }

  @Test
  fun legacyReviewDefaultsToNoCancellation() {
    val json = """{"id":"request","requester":"user","origin_device":"device","instance":"instance",
      "access":"a","duration":"d","reason":"r","expires_at":"t","votes_have":0,"votes_need":1,
      "status":"pending","can_approve":false,"can_decline":false,"version":"v1"}"""
    assertFalse(Json.decodeFromString<Review>(json).display(session).canCancel)
    val optedIn = json.dropLast(1) + ",\"can_cancel\":true}"
    assertTrue(Json.decodeFromString<Review>(optedIn).display(session).canCancel)
  }

  @Test
  fun signedCancelFixtureAndPostHaveNoNote() {
    assertEquals("jit-decision-v1\ninstance\nenrollment\nrequest\ndigest\ncancel\nnonce\n4102444800",
        cancel.input(session, own, challenge, "").decodeToString())
    assertEquals(mapOf("nonce" to "nonce", "signature" to "proof"), cancel.body(challenge, "proof", ""))
    assertTrue(runCatching { cancel.input(session, own, challenge, "note") }.isFailure)
    assertTrue(runCatching { cancel.body(challenge, "proof", "note") }.isFailure)
  }

  @Test
  fun wrongOrExpiredChallengeCannotBeUsedForCancellation() {
    for (bad in listOf(Challenge("approve", "nonce", challenge.expires),
        Challenge("decline", "nonce", challenge.expires), Challenge("cancel", "nonce", 0))) {
      assertTrue(runCatching { cancel.input(session, own, bad, "") }.isFailure)
      assertTrue(runCatching { cancel.body(bad, "proof", "") }.isFailure)
    }
  }

  @Test
  fun onlyActionableApproversProduceAlertsAndBadges() {
    val ownRow = own.copy(digest = "")
    val onlyOwn = JitState().withInbox(Pending(listOf(ownRow), false))
    assertEquals(listOf(ownRow), onlyOwn.pending)
    assertTrue(onlyOwn.approvalRows.isEmpty())
    assertEquals(0, onlyOwn.approvalCount)
    val other = ownRow.copy(id = "other", canCancel = false, canApprove = true, canDecline = true)
    val selfApproval = ownRow.copy(id = "self", canApprove = true)
    val rows = listOf(ownRow, other, selfApproval, other.copy(id = "inactive", canApprove = false,
        canDecline = false), other.copy(id = "old", stale = true))
    val mixed = onlyOwn.withInbox(Pending(rows, false))
    assertEquals(rows, mixed.pending)
    assertEquals(listOf(other, selfApproval), mixed.approvalRows)
    assertEquals(2, mixed.approvalCount)
  }

  @Test
  fun crossDeviceUpdateInvalidatesCancelButSentPostRetainsItsResult() {
    val open = JitState(openId = own.id, review = own)
    val removed = Pending(emptyList(), false)
    val lostPermission = Pending(listOf(own.copy(digest = "", canCancel = false)), false)
    for (inbox in listOf(removed, lostPermission)) {
      val next = open.withInbox(inbox).withDetail(own)
      assertNull(next.review)
      assertNull(next.openId)
      assertEquals(REQUEST_CHANGED, next.message)
    }
    val waiting = open.copy(busy = true, submitting = true).withInbox(removed)
    assertTrue(waiting.submitting)
    assertNull(waiting.message)
    assertEquals("Request cancelled.", waiting.recorded(Outcome(own.id, "cancelled", 0, 1)).message)
  }
}
