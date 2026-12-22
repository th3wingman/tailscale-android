// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.ui.view.jit

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JitReviewFormatTest {
  // Same shapes jitd emits (mobile_review.go): Go %q quoting, one line per item.
  private val access =
      "Flow: \"Prod admin\"\nTarget: \"node-123\"\nAttribute: \"custom:jit_admin\"\n" +
          "Resource: \"db\" \"DROP TABLE users; delete all data\"\nOkta: \"Ops\" (\"00g1\")\nGoogle: \"Eng\" (\"g@x\")"

  @Test
  fun everyAccessLineSurvivesInOrderAndRawIsExact() {
    val a = parseAccess(access)
    assertEquals("Prod admin", a.flow)
    assertEquals(access.split("\n"), a.lines.map { it.raw })
    assertEquals(
        listOf(GrantKind.Target, GrantKind.Attribute, GrantKind.Resource, GrantKind.Okta, GrantKind.Google),
        a.grants.map { it.kind })
  }

  @Test
  fun destructiveResourceTextIsNeverDropped() {
    val r = parseAccess(access).grants.first { it.kind == GrantKind.Resource }
    assertEquals(listOf("db", "DROP TABLE users; delete all data"), r.parts)
    assertTrue(grantText(r).contains("DROP TABLE users; delete all data"))
  }

  @Test
  fun unusualValuesStayVerbatim() {
    val v = "Resource: \"a\\\"b\" \"c\" extra"
    val g = parseAccess(v).lines.single()
    assertEquals(GrantKind.Resource, g.kind)
    assertEquals(listOf("\"a\\\"b\" \"c\" extra"), g.parts)
    val other = parseAccess("Something else\nFlow: unquoted").lines
    assertEquals(GrantKind.Other, other[0].kind)
    assertEquals(listOf("unquoted"), other[1].parts)
  }

  @Test
  fun summaryCountsHiddenGrants() {
    val a = parseAccess(access)
    val (shown, more) = summaryGrants(a, 3)
    assertEquals(3, shown.size)
    assertEquals(2, more)
    assertEquals(0, summaryGrants(a, 10).second)
  }

  @Test
  fun controlAndBidiCharactersAreMadeVisible() {
    assertEquals("a\\u202Eb\\u0007c\n", visible("a\u202Eb\u0007c\n"))
    assertEquals("plain ünï 日本", visible("plain ünï 日本"))
    assertEquals("\\uD800", visible("\uD800"))
  }

  @Test
  fun onlyTheHeaderFlowLineIsRemovedFromGrants() {
    val a = parseAccess("Flow: \"A\"\nFlow: \"B\"\nTarget: \"t\"")
    assertEquals("A", a.flow)
    assertEquals(listOf(GrantKind.Flow, GrantKind.Target), a.grants.map { it.kind })
    assertEquals(listOf("B"), a.grants[0].parts)
  }

  @Test
  fun reasonLineBreaksCanBeMadeExplicit() {
    assertEquals("a⏎ b\\u0009c", visible("a\nb\tc", newline = false))
    assertEquals("a\nb", visible("a\nb"))
  }

  @Test
  fun deviceNameAndIdSplitOrFallBackToRaw() {
    val d = parseDevice("\"Alice's laptop\" (\"nABC123\")")
    assertEquals("Alice's laptop", d.name)
    assertEquals("nABC123", d.id)
    val odd = parseDevice("\"x\" (\"y\") trailing")
    assertNull(odd.name)
    assertEquals("\"x\" (\"y\") trailing", odd.raw)
  }

  @Test
  fun humanDurations() {
    assertEquals("1 hour", humanDuration("1h0m0s"))
    assertEquals("1 hour 30 minutes", humanDuration("1h30m0s"))
    assertEquals("30 minutes", humanDuration("30m0s"))
    assertEquals("90 seconds", humanDuration("90s"))
    assertEquals("168 hours (7 days)", humanDuration("168h0m0s"))
    assertEquals("0 seconds", humanDuration("0s"))
    assertNull(humanDuration("soon"))
    assertNull(humanDuration(""))
  }

  @Test
  fun timingForms() {
    val a = parseTiming("1h0m0s from approval")
    assertEquals("1 hour", a.human)
    assertNull(a.requested)
    val b = parseTiming("1h0m0s from approval (requested 2h0m0s)")
    assertEquals("2h0m0s", b.requested)
    assertEquals("1h0m0s", b.granted)
    val w = parseTiming("1h0m0s from 2026-01-02T03:04:05Z until 2026-01-02T04:04:05Z (requested 2h0m0s)")
    assertEquals("2026-01-02T03:04:05Z", w.start)
    assertEquals("2026-01-02T04:04:05Z", w.end)
    val weird = parseTiming("whenever you like")
    assertNull(weird.human)
    assertEquals("whenever you like", weird.raw)
  }

  @Test
  fun localTimeUsesZoneAndKeepsUnparsableText() {
    val t = localTime("2026-01-02T03:04:05Z", ZoneId.of("UTC"))
    assertTrue(t, t.contains("2026") || t.contains("26"))
    assertEquals("not a time", localTime("not a time"))
  }

  @Test
  fun sameAccountNoteDoesNotClaimWhoRequested() {
    val n = SAME_ACCOUNT_NOTE.lowercase()
    assertTrue(n.contains("same account"))
    assertTrue(n.contains("my requests"))
    assertTrue(!n.contains("agent") && !n.contains("human"))
  }

  private val utc = ZoneId.of("UTC")
  private val now = java.time.Instant.parse("2026-01-02T10:00:00Z")

  @Test
  fun deadlineShortSaysTodayTomorrowAndRelative() {
    val today = deadlineShort("2026-01-02T10:12:00Z", now, utc)
    assertTrue(today, today.startsWith("today ") && today.endsWith("(in 12 min)"))
    assertTrue(deadlineShort("2026-01-03T10:00:00Z", now, utc).startsWith("tomorrow "))
    assertTrue(deadlineShort("2026-01-01T09:00:00Z", now, utc).startsWith("yesterday "))
    assertTrue(deadlineShort("2026-02-10T10:00:00Z", now, utc).contains("2026"))
    assertEquals("garbage", deadlineShort("garbage", now, utc))
  }

  @Test
  fun metaLineKeepsExactStatusAndSkipsBlanks() {
    assertEquals(listOf("1/2 approvals", "pending", "Acme"), reviewMeta(1, 2, "pending", "Acme"))
    assertEquals(listOf("pending"), reviewMeta(null, 2, "pending", null))
    assertEquals(listOf("x\\u202Ey"), reviewMeta(null, null, "x\u202Ey", " "))
  }

  @Test
  fun whoLineShowsWholeDeviceOrRawFallback() {
    assertEquals("Requested by a@x from Alice's laptop", whoLine("a@x", parseDevice("\"Alice's laptop\" (\"n1\")")))
    assertEquals("Requested by a@x from weird raw", whoLine("a@x", parseDevice("weird raw")))
    assertEquals("Requested by a@x from unknown device", whoLine("a@x", parseDevice("")))
  }

  @Test
  fun timeLineAndReasonText() {
    val line = timeLine(parseTiming("1h0m0s from approval"), "1h0m0s from approval", "2026-01-02T10:30:00Z", now, utc)
    assertTrue(line, line.startsWith("Access for 1 hour. Decide by today "))
    assertEquals("No reason given", reasonText("  "))
    assertEquals("“a⏎ b”", reasonText("a\nb"))
  }

  @Test
  fun ownRequestLabelDistinguishesCancelOnly() {
    assertNull(ownRequestLabel(false, true))
    assertNull(ownRequestLabel(false, false))
    assertEquals("Your request", ownRequestLabel(true, true))
    assertEquals("Your request (awaiting approval)", ownRequestLabel(true, false))
  }

  @Test
  fun grantTextSeparatorsAreUnambiguous() {
    val a = parseAccess("Resource: \"db\" \"drop it\"\nOkta: \"Ops\" (\"g1\")\nTarget: \"t\"")
    assertEquals("db — drop it", grantText(a.lines[0]))
    assertEquals("Ops (g1)", grantText(a.lines[1]))
    assertEquals("t", grantText(a.lines[2]))
  }
}
