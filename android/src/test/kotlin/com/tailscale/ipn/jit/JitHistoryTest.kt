// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JitHistoryTest {
  private val time = 1_800_000_000L
  private val row = JitHistoryEntry("r", "Workflow", "Requester", "approved", "Actor", time,
      "1h", time + 3600, "Resource")
  private val json = """{"requests":[{"id":"r","workflow":"Workflow","requester":"Requester",
    "status":"approved","actor":"Actor","at":1800000000,"duration":"1h",
    "expires":1800003600,"access":"Resource"}],"truncated":false}"""

  @Test
  fun strictWireHasAllFieldsAndNoActions() {
    val response = Json.decodeFromString<JitHistoryResponse>(json).checked(time)
    assertEquals(row, response.requests.single())
    assertFalse(response.truncated)
    for (invalid in listOf(
        json.replace(",\"truncated\":false", ""),
        json.replace("\"actor\":\"Actor\",", ""),
        json.replace("\"expires\":1800003600,", ""),
        json.replace("\"truncated\":false", "\"truncated\":false,\"actions\":[]"),
        json.replace("\"access\":\"Resource\"", "\"access\":\"Resource\",\"token\":\"synthetic\""))) {
      assertTrue(runCatching { Json.decodeFromString<JitHistoryResponse>(invalid) }
          .exceptionOrNull() is SerializationException)
    }
  }

  @Test
  fun contextDecodesWithoutRelaxingLegacyHistoryOrExportingNotes() {
    val context = """{"reason":"Investigate reporting","notes":[
        {"actor":"Avery","text":"Ticket verified","declined":false}]}"""
    val wire = json.replace("{\"id\"", "{\"context\":$context,\"id\"")
    val item = Json.decodeFromString<JitHistoryResponse>(wire).checked(time).requests.single()
    assertEquals("Investigate reporting", item.context?.reason)
    assertEquals("Ticket verified", item.context?.notes?.single()?.text)
    val state = JitState(history = listOf(item))
    for (s in listOf(diagnosticsText(state), item.toString())) {
      assertFalse(s.contains("Investigate reporting"))
      assertFalse(s.contains("Ticket verified"))
    }
    assertNull(Json.decodeFromString<JitHistoryResponse>(json).checked(time).requests.single().context)
    for (invalid in listOf(wire.replace("Ticket verified", "unsafe\\u202e"),
        wire.replace("Investigate reporting", "control\\u0000"),
        wire.replace("\"declined\":false", "\"declined\":true"))) {
      assertTrue(runCatching { Json.decodeFromString<JitHistoryResponse>(invalid).checked(time) }.isFailure)
    }
  }

  @Test
  fun unknownActorAndExpiryRemainExplicitAndTruncationSurvives() {
    val response = JitHistoryResponse(listOf(row.copy(actor = "", access = "", expires = 0)), true)
        .checked(time)
    assertEquals("", response.requests.single().actor)
    assertEquals(0L, response.requests.single().expires)
    assertTrue(response.truncated)
  }

  @Test
  fun onlyRecentTerminalRowsWithValidUniqueIdsAreAccepted() {
    for (bad in listOf(row.copy(status = "pending"), row.copy(status = "other"),
        row.copy(id = "../r"), row.copy(at = -1), row.copy(expires = -1),
        row.copy(actor = "bad\nvalue"), row.copy(access = "bad\u202evalue"))) {
      assertTrue(runCatching { JitHistoryResponse(listOf(bad), false).checked(time) }.isFailure)
    }
    assertTrue(runCatching { JitHistoryResponse(listOf(row, row), false).checked(time) }.isFailure)
    assertEquals(6, historyStatuses.size)
    for (status in historyStatuses) {
      assertEquals(status, JitHistoryResponse(listOf(row.copy(status = status)), false)
          .checked(time).requests.single().status)
    }
  }

  @Test
  fun twentyFourHourWindowNewestFirstAndStableTies() {
    val rows = listOf(row.copy(id = "old", at = time - JIT_HISTORY_WINDOW - 1),
        row.copy(id = "tie1", at = time - 1), row.copy(id = "future", at = time + JIT_HISTORY_CLOCK_SKEW + 1),
        row.copy(id = "first"), row.copy(id = "tie2", at = time - 1),
        row.copy(id = "boundary", at = time - JIT_HISTORY_WINDOW))
    assertEquals(listOf("first", "tie1", "tie2", "boundary"),
        JitHistoryResponse(rows, false).checked(time).requests.map { it.id })
  }

  @Test
  fun readOnlyHistoryToleratesThreeMinuteDeviceClockLag() {
    val result = JitHistoryResponse(listOf(row.copy(at = time + JIT_HISTORY_CLOCK_SKEW)), false)
        .checked(time)
    assertEquals(time + 180, result.requests.single().at)
    // History does not contain a signing digest, version, or permission fields.
    assertFalse(json.contains("can_approve"))
  }

  @Test
  fun boundedAtTwoHundredRows() {
    val rows = (0 until JIT_HISTORY_LIMIT).map { row.copy(id = "r$it") }
    assertEquals(200, JitHistoryResponse(rows, true).checked(time).requests.size)
    assertTrue(runCatching {
      JitHistoryResponse(rows + row.copy(id = "extra"), true).checked(time)
    }.isFailure)
  }

  @Test
  fun clearingSensitiveHistoryDoesNotChangeLiveReviewOrPolicy() {
    val review = JitReview(id = "review", digest = "synthetic", canApprove = true)
    val original = JitState(history = listOf(row), historyTruncated = true,
        historyError = "old error", historyLoading = true, review = review,
        authPolicy = JitAuthPolicy.BIOMETRIC, submitting = true)
    val cleared = original.withoutHistory()
    assertTrue(cleared.history.isEmpty())
    assertFalse(cleared.historyTruncated)
    assertFalse(cleared.historyLoading)
    assertNull(cleared.historyError)
    assertEquals(review, cleared.review)
    assertTrue(cleared.submitting)
    assertEquals(JitAuthPolicy.BIOMETRIC, cleared.authPolicy)
    assertTrue(historyFailure(404).contains("unavailable on this server"))
  }
}
