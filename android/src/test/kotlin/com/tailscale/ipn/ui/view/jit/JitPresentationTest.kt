package com.tailscale.ipn.ui.view.jit

import com.tailscale.ipn.jit.JitHistoryContext
import com.tailscale.ipn.jit.JitHistoryEntry
import com.tailscale.ipn.jit.JitHistoryNote
import com.tailscale.ipn.jit.JitReview
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JitPresentationTest {
  private val now = 1_800_000_000L
  private fun entry(
      id: String = "r1", at: Long = now - 60, status: String = "approved", expires: Long = now + 600,
  ) = JitHistoryEntry(
      id = id, workflow = "Database access", requester = "Avery", status = status, actor = "Morgan",
      at = at, duration = "10m", expires = expires, access = "Resource: reporting database",
  )

  @Test fun historyWindowExcludesOldInvalidAndExcessivelyFutureTimes() {
    assertTrue(historyInWindow(entry(at = now), now))
    assertTrue(historyInWindow(entry(at = now - 86_399), now))
    assertFalse(historyInWindow(entry(at = now - 86_400), now))
    assertFalse(historyInWindow(entry(at = now - 86_401), now))
    assertTrue(historyInWindow(entry(at = now + 1), now))
    assertTrue(historyInWindow(entry(at = now + 180), now))
    assertEquals(now + 180,
        historyRows(listOf(entry(at = now + 180)), "", HistoryFilter.All, now).single().at)
    assertFalse(historyInWindow(entry(at = now + 181), now))
    assertFalse(historyInWindow(entry(at = 0), now))
    assertFalse(historyInWindow(entry(at = -1), now))
  }

  @Test fun onlyKnownFinalStatusesAreHistory() {
    HistoryFilter.entries.mapNotNull { it.status }.forEach {
      assertTrue(it, historyInWindow(entry(status = it), now))
    }
    listOf("pending", "", "APPROVED", "unknown").forEach {
      assertFalse(it, historyInWindow(entry(status = it), now))
    }
    assertEquals("Unavailable", historyStatus(entry(status = "unknown")))
  }

  @Test fun historySearchIsTrimmedCaseInsensitiveAndCoversDisplayFields() {
    listOf(" DATABASE ", "avery", "MORGAN", "reporting", "approved", "10m").forEach {
      assertEquals(it, 1, historyRows(listOf(entry()), it, HistoryFilter.All, now).size)
    }
    assertTrue(historyRows(listOf(entry()), "missing", HistoryFilter.All, now).isEmpty())
  }

  @Test fun historySearchIncludesReasonsAndHumanNotes() {
    val row = entry(status = "declined").copy(context = JitHistoryContext("Check latency",
        listOf(JitHistoryNote("Sam", "Need incident number", true))))
    for (query in listOf(" LATENCY ", "incident", "sam")) {
      assertEquals(listOf(row), historyRows(listOf(row), query, HistoryFilter.Declined, now))
      assertTrue(historyRows(listOf(row), query, HistoryFilter.Approved, now).isEmpty())
    }
  }

  @Test fun historySearchDoesNotExposeIdentifiers() {
    val row = entry(id = "hidden-identifier")
    assertTrue(historyRows(listOf(row), "hidden-identifier", HistoryFilter.All, now).isEmpty())
  }

  @Test fun historyStatusFilterCombinesWithSearchAndWindow() {
    val rows = listOf(entry(), entry(id = "r2", status = "declined"), entry(id = "old", at = now - 86_400))
    assertEquals(listOf("r2"), historyRows(rows, "Avery", HistoryFilter.Declined, now).map { it.id })
    assertEquals(listOf("r1"), historyRows(rows, "Avery", HistoryFilter.Approved, now).map { it.id })
    assertTrue(historyRows(rows, "Other person", HistoryFilter.Approved, now).isEmpty())
  }

  @Test fun historyNewestFirstStableTiesAndDuplicateIdsDeduplicated() {
    val rows = listOf(entry(id = "older", at = now - 5), entry(id = "a", at = now - 1),
        entry(id = "b", at = now - 1), entry(id = "a", at = now - 2))
    assertEquals(listOf("a", "b", "older"), historyRows(rows, "", HistoryFilter.All, now).map { it.id })
  }

  @Test fun approvedAndScheduledNeverImplyActiveAccessPastExpiry() {
    listOf("approved", "scheduled").forEach { status ->
      assertEquals("Access window ended", historyAccessState(entry(status = status, expires = now), now))
      assertEquals("Access window ended", historyAccessState(entry(status = status, expires = now - 1), now))
      assertEquals("Access end time unavailable", historyAccessState(entry(status = status, expires = 0), now))
      assertEquals("Access end time unavailable", historyAccessState(entry(status = status, expires = -1), now))
    }
    assertTrue(historyAccessState(entry(), now).startsWith("Approved · ends "))
    assertTrue(historyAccessState(entry(status = "scheduled"), now).startsWith("Scheduled · ends "))
    assertEquals("Revoked", historyAccessState(entry(status = "revoked"), now))
    assertEquals("Declined", historyAccessState(entry(status = "declined"), now))
  }

  @Test fun pendingFiltersSeparateReviewAndOwnWithoutLosingReadOnlyRows() {
    val reviewer = JitReview(canApprove = true)
    val decliner = JitReview(canDecline = true)
    val own = JitReview(canCancel = true)
    val readonly = JitReview()
    assertTrue(pendingMatches(reviewer, "", PendingFilter.Review))
    assertTrue(pendingMatches(decliner, "", PendingFilter.Review))
    assertFalse(pendingMatches(own, "", PendingFilter.Review))
    assertTrue(pendingMatches(own, "", PendingFilter.Own))
    assertFalse(pendingMatches(reviewer, "", PendingFilter.Own))
    assertTrue(pendingMatches(readonly, "", PendingFilter.All))
  }

  @Test fun pendingSearchCoversVisibleTermsAndNeverChangesPermissions() {
    val row = JitReview(requester = "Avery", originDevice = "Laptop", access = "Resource: db",
        reason = "Incident", status = "pending", canCancel = true)
    listOf(" AVERY ", "laptop", "RESOURCE", "incident", "pending").forEach {
      assertTrue(it, pendingMatches(row, it, PendingFilter.All))
    }
    assertFalse(pendingMatches(row, "incident", PendingFilter.Review))
    assertFalse(pendingMatches(row, "missing", PendingFilter.All))
    assertTrue(row.canCancel)
    assertFalse(row.canApprove)
  }

  @Test fun pendingExpiryFailsClosedForMissingOrInvalidAndAtBoundary() {
    fun row(seconds: Long) = JitReview(expiresAt = Instant.ofEpochSecond(seconds).toString())
    assertFalse(pendingExpired(row(now + 1), now))
    assertTrue(pendingExpired(row(now), now))
    assertTrue(pendingExpired(row(now - 1), now))
    assertTrue(pendingExpired(JitReview(expiresAt = "not-a-date"), now))
    assertTrue(pendingExpired(JitReview(), now))
  }

  @Test fun renewalThresholdIsExactlyThirtyDaysBeforeExpiry() {
    val expires = now + 2_592_000
    assertTrue(renewalLabel(expires, now - 1).startsWith("Automatic renewal from "))
    assertEquals("Automatic renewal window is open", renewalLabel(expires, now))
    assertEquals("Automatic renewal window is open", renewalLabel(expires, now + 1))
    assertEquals("Pairing expired", renewalLabel(now, now))
    assertEquals("Pairing expired", renewalLabel(now - 1, now))
    assertEquals("Pairing expiry unknown", renewalLabel(null, now))
    assertEquals("Pairing expiry unknown", renewalLabel(0, now))
  }

  @Test fun epochDisplayHandlesAbsentAndOutOfRangeSafely() {
    val utc = ZoneId.of("UTC")
    assertEquals("Unknown", epochLabel(null, utc))
    assertEquals("Unknown", epochLabel(0, utc))
    assertEquals("Unknown", epochLabel(-1, utc))
    assertEquals("Unknown", epochLabel(Long.MAX_VALUE, utc))
    assertFalse(epochLabel(now, utc).contains("Unknown"))
  }

  @Test fun searchesUseTheSameControlCharacterRenderingAsTheScreen() {
    val row = entry().copy(workflow = "Ops\u202Eadmin")
    assertEquals(listOf(row), historyRows(listOf(row), "\\u202E", HistoryFilter.All, now))
    assertTrue(pendingMatches(JitReview(requester = "A\u0007B"), "\\u0007", PendingFilter.All))
  }
}
