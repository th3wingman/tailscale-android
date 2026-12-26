// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JitRenewalTest {
  private val at = 1_900_000_000L
  private val day = 86_400L
  private val fixtures by lazy {
    javaClass.getResourceAsStream("/jit-renewal-fixtures.json")!!.bufferedReader().use {
      Json.parseToJsonElement(it.readText()).jsonObject
    }
  }

  private fun cert(name: String) = fixtures.getValue(name).jsonPrimitive.content
  private fun session(policy: JitAuthPolicy = JitAuthPolicy.BIOMETRIC) = Session(
      "synthetic-profile", "https://jit.example.ts.net:8443",
      Enrollment("synthetic-instance", "synthetic@example.test", "synthetic-enrollment", "",
          at + day, cert("legacy")), policy)
  private fun result(name: String = "renewed", expires: Long = at + RENEWAL_LIFETIME) =
      Renewal(expires, cert(name))

  @Test fun legacy24HourSessionIsImmediatelyEligible() {
    assertTrue(renewalDue(at + day, at))
    assertEquals(0L, renewalDelay(at + day, at))
  }

  @Test fun thresholdIsInclusiveButExpiryIsNot() {
    val expires = at + RENEWAL_LIFETIME
    val threshold = expires - RENEWAL_WINDOW
    assertEquals(1L, renewalDelay(expires, threshold - 1))
    assertFalse(renewalDue(expires, threshold - 1))
    assertTrue(renewalDue(expires, threshold))
    assertTrue(renewalDue(expires, expires - 1))
    assertFalse(renewalDue(expires, expires))
    assertFalse(renewalDue(expires, expires + 1))
  }

  @Test fun ninetyDayEnrollmentStillAcceptsLegacyServers() {
    for (expires in listOf(at + 1, at + day, at + RENEWAL_LIFETIME,
        at + RENEWAL_LIFETIME + RENEWAL_CLOCK_SKEW)) {
      validateEnrollmentExpiry(expires, at)
    }
    for (expires in listOf(at - 1, at, at + RENEWAL_LIFETIME + RENEWAL_CLOCK_SKEW + 1)) {
      assertTrue(runCatching { validateEnrollmentExpiry(expires, at) }.isFailure)
    }
  }

  @Test fun clockCorrectionRecalculatesTheThreshold() {
    val expires = at + RENEWAL_LIFETIME
    assertEquals(RENEWAL_LIFETIME - RENEWAL_WINDOW, renewalDelay(expires, at))
    assertEquals(RENEWAL_LIFETIME - RENEWAL_WINDOW + day, renewalDelay(expires, at - day))
    assertEquals(0L, renewalDelay(expires, expires - 10))
  }

  @Test fun sixtySecondDeviceLagAcceptsTheServerCertificate() {
    validateEnrollmentExpiry(at + RENEWAL_LIFETIME, at - 60)
    assertEquals(at + RENEWAL_LIFETIME, renewedSession(session(), result(), at - 60).auth.expires)
  }

  @Test fun twoHundredSecondDeviceLagIsRejected() {
    assertTrue(runCatching {
      validateEnrollmentExpiry(at + RENEWAL_LIFETIME, at - 200)
    }.isFailure)
    assertTrue(runCatching { renewedSession(session(), result(), at - 200) }.isFailure)
  }

  @Test fun definitiveProfileMismatchResetsOnlyTheMatchingGeneration() {
    assertEquals(ProfileRestoreAction.RESET, profileRestoreAction(Result.success(false), 2, 2))
    assertEquals(ProfileRestoreAction.ACTIVATE, profileRestoreAction(Result.success(true), 2, 2))
  }

  @Test fun transientProfileErrorsAndTimeoutsPropagateToThePreservingRetryPath() {
    for (failure in listOf(java.io.IOException(), IllegalStateException("synthetic timeout"))) {
      assertSame(failure, runCatching {
        profileRestoreAction(Result.failure(failure), 2, 2)
      }.exceptionOrNull())
    }
  }

  @Test fun staleProfileResultsCannotResetOrActivateAReplacement() {
    for (matching in listOf(Result.success(true), Result.success(false),
        Result.failure(java.io.IOException()))) {
      assertEquals(ProfileRestoreAction.IGNORE, profileRestoreAction(matching, 2, 3))
    }
  }

  @Test fun early409NeverPostsOrAdvancesAFailureNotice() {
    for (previous in RenewalNotice.entries) {
      for (expires in listOf(at + day, at + RENEWAL_WINDOW)) {
        assertEquals(RenewalNotice.NONE, nextRenewalNotice(expires, previous, 409, at))
      }
    }
  }

  @Test fun unreadableSessionWarnsOnceAndKeepsEarlyRetryQuiet() {
    assertEquals(RenewalNotice.FIRST, nextRenewalNotice(null, RenewalNotice.NONE, null, at))
    assertEquals(RenewalNotice.NONE, nextRenewalNotice(null, RenewalNotice.FIRST, null, at))
    assertEquals(RenewalNotice.NONE, nextRenewalNotice(null, RenewalNotice.NONE, 409, at))
  }

  @Test fun firstGenuineFailurePostsOnceDespiteRepeatedRetries() {
    val expires = at + RENEWAL_WINDOW
    for (status in listOf(null, 401, 403, 404, 429, 500, 503)) {
      assertEquals(RenewalNotice.FIRST, nextRenewalNotice(expires, RenewalNotice.NONE, status, at))
      assertEquals(RenewalNotice.NONE, nextRenewalNotice(expires, RenewalNotice.FIRST, status, at + 30))
    }
  }

  @Test fun oneReminderIsAllowedAtTheInclusiveSevenDayBoundary() {
    val expires = at + RENEWAL_WINDOW
    val reminderAt = expires - RENEWAL_REMINDER_WINDOW
    assertEquals(RenewalNotice.NONE, nextRenewalNotice(expires, RenewalNotice.FIRST, 404, reminderAt - 1))
    assertEquals(RenewalNotice.REMINDER, nextRenewalNotice(expires, RenewalNotice.FIRST, 404, reminderAt))
    assertEquals(RenewalNotice.NONE, nextRenewalNotice(expires, RenewalNotice.REMINDER, 404, reminderAt + 30))
  }

  @Test fun firstFailureAlreadyNearExpiryConsumesTheReminderSlot() {
    assertEquals(RenewalNotice.REMINDER, nextRenewalNotice(at + day, RenewalNotice.NONE, 404, at))
    assertEquals(RenewalNotice.NONE, nextRenewalNotice(at + day, RenewalNotice.REMINDER, 404, at + 30))
  }

  @Test fun persistedNoticePhaseSurvivesRestartButDoesNotLeakToAnotherCertificate() {
    for (phase in RenewalNotice.entries) {
      val saved = "synthetic-cert:${phase.name}"
      assertEquals(phase, renewalNoticePhase(saved, "synthetic-cert"))
      assertEquals(RenewalNotice.NONE, renewalNoticePhase(saved, "replacement-cert"))
    }
    assertEquals(RenewalNotice.NONE, renewalNoticePhase(null, "synthetic-cert"))
    assertEquals(RenewalNotice.NONE, renewalNoticePhase("malformed", "synthetic-cert"))
  }

  @Test fun expiredPairingsNeverPostRenewalFailureNotices() {
    for (expires in listOf(at - 1, at)) {
      assertEquals(RenewalNotice.NONE, nextRenewalNotice(expires, RenewalNotice.NONE, 500, at))
    }
  }

  @Test fun early409RetainsReviewAndUserStatusWithoutCallingItAFailure() {
    val before = JitState(message = "Keep user status", busy = true, submitting = true,
        review = JitReview(id = "synthetic-request"), expiresAt = at + day)
    val waiting = before.renewalFailed(409)
    assertEquals(before, waiting.copy(renewalStatus = before.renewalStatus))
    assertTrue(waiting.renewalStatus!!.contains("not due"))
    assertFalse(waiting.renewalStatus.contains("failed"))
  }

  @Test fun replacementPreservesIdentityAndBothPolicies() {
    for (policy in JitAuthPolicy.entries) {
      val before = session(policy)
      val after = renewedSession(before, result(), at)
      assertEquals(before.profile, after.profile)
      assertEquals(before.origin, after.origin)
      assertEquals(before.authPolicy, after.authPolicy)
      assertEquals(before.auth.instance, after.auth.instance)
      assertEquals(before.auth.login, after.auth.login)
      assertEquals(before.auth.enrollment, after.auth.enrollment)
      assertEquals(before.auth.token, after.auth.token)
      assertEquals(at + RENEWAL_LIFETIME, after.auth.expires)
      assertNotEquals(before.renewalId, after.renewalId)
      assertEquals(at + day, before.auth.expires)
    }
  }

  @Test fun lostResponseRetryAcceptsTheSameReplacementWithoutExtendingIt() {
    val before = session()
    val first = renewedSession(before, result(), at)
    val retry = renewedSession(before, result(), at + 120)
    assertEquals(first.persisted(), retry.persisted())
    assertEquals(at + RENEWAL_LIFETIME, retry.auth.expires)
  }

  @Test fun changedTransportKeyIsRejected() {
    assertTrue(runCatching { renewedSession(session(), result("wrong_key"), at) }.isFailure)
  }

  @Test fun expiredPreviousLeafCannotBeRenewed() {
    assertTrue(runCatching { renewedSession(session(), result(), at + day) }.isFailure)
  }

  @Test fun sameOrShorterExpiryCannotReplaceSession() {
    for (expires in listOf(at, at + day - 1, at + day)) {
      assertTrue(runCatching { renewedSession(session(), result(expires = expires), at) }.isFailure)
    }
  }

  @Test fun certificateExpiryMustMatchResponseExactly() {
    assertTrue(runCatching {
      clientCertificate(cert("renewed"), at + RENEWAL_LIFETIME - 1, at)
    }.isFailure)
    assertEquals(at + RENEWAL_LIFETIME,
        clientCertificate(cert("renewed"), at + RENEWAL_LIFETIME, at).notAfter.time / 1000)
  }

  @Test fun expiredFutureAndServerOnlyCertificatesAreRejected() {
    assertTrue(runCatching { clientCertificate(cert("expired"), at - 1, at) }.isFailure)
    for (name in listOf("future", "server_only")) {
      assertTrue(runCatching { clientCertificate(cert(name), at + RENEWAL_LIFETIME, at) }.isFailure)
    }
  }

  @Test fun malformedAndTrailingDerAreRejected() {
    val trailing = (Base64.getUrlDecoder().decode(cert("renewed")) + byteArrayOf(0)).encoded()
    for (encoded in listOf("", "!", trailing)) {
      assertTrue(runCatching { clientCertificate(encoded, at + RENEWAL_LIFETIME, at) }.isFailure)
    }
  }

  @Test fun strictRenewalShapeRejectsMissingAndAdditionalFields() {
    for (encoded in listOf("{}", """{"expires":1}""",
        """{"expires":1,"client_cert":"","token":""}""")) {
      assertTrue(runCatching { Json.decodeFromString<Renewal>(encoded) }.isFailure)
    }
  }

  @Test fun rotatedSessionRestoresWithTheSamePolicyAndNewCertificate() {
    val rotated = renewedSession(session(JitAuthPolicy.SCREEN_LOCK), result(), at)
    val restored = restoreSession(rotated.persisted())
    assertEquals(rotated.persisted(), restored.persisted())
    assertEquals(JitAuthPolicy.SCREEN_LOCK, restored.authPolicy)
    assertEquals(rotated.renewalId, restored.renewalId)
    clientCertificate(restored.auth.client_cert, restored.auth.expires, at)
  }

  @Test fun staleDeletedAndReplacedRecordsCannotBeOverwritten() {
    for (initial in listOf(null, "different-pairing", "already-renewed")) {
      var saved = initial
      var writes = 0
      assertFalse(commitMatchingSession("old", "new", { saved }, { saved = it; writes++; true }))
      assertEquals(initial, saved)
      assertEquals(0, writes)
    }
  }

  @Test fun duplicateCommitCannotReactivatePreviousGeneration() {
    var saved: String? = "old"
    val write: (String) -> Boolean = { saved = it; true }
    assertTrue(commitMatchingSession("old", "new", { saved }, write))
    assertFalse(commitMatchingSession("old", "new", { saved }, write))
    assertEquals("new", saved)
  }

  @Test fun storageFailureRollsBackPreferencesMemoryAsWellAsActivation() {
    var saved: String? = "old"
    var writes = 0
    assertFalse(commitMatchingSession("old", "new", { saved }, {
      saved = it
      ++writes > 1
    }))
    assertEquals("old", saved)
    assertEquals(2, writes)
  }

  @Test fun storageExceptionAlsoPreservesOldRecord() {
    var saved: String? = "old"
    assertFalse(commitMatchingSession("old", "new", { saved }, {
      saved = it
      if (it == "new") throw java.io.IOException()
      true
    }))
    assertEquals("old", saved)
  }

  @Test fun authRevocationDisablePolicyAndTransientRenewalFailuresNeverResetTheUiSession() {
    val review = JitReview(id = "synthetic-request", canApprove = true)
    val before = JitState(profileId = "synthetic-profile", enabled = true,
        expiresAt = at + day, review = review, busy = true, submitting = true,
        message = "Keep the security prompt", sessionGeneration = 3)
    for (status in listOf(null, 401, 403, 404, 409, 429, 500, 503)) {
      val failed = before.renewalFailed(status)
      assertEquals(before, failed.copy(renewalStatus = before.renewalStatus))
      assertTrue(failed.renewalStatus!!.contains("retry"))
    }
  }

  @Test fun renewalDoesNotResetReviewPermissionsMessagesOrSecurityFlags() {
    val review = JitReview(id = "synthetic-request", canApprove = true, digest = "synthetic-digest")
    val before = JitState(authPolicy = JitAuthPolicy.SCREEN_LOCK, enabled = true, busy = true,
        pending = listOf(review), review = review, openId = review.id, submitting = true,
        message = "Keep this review message", connected = true)
    val after = before.withRenewedSession(session(), 2)
    assertSame(review, after.review)
    assertSame(before.pending, after.pending)
    assertEquals(before.copy(connected = false, expiresAt = at + day,
        renewalStatus = "Pairing renewed automatically.", sessionGeneration = 2), after)
  }
}
