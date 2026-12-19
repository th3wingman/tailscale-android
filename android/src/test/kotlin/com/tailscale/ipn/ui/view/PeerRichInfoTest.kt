// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.ui.view

import com.tailscale.ipn.ui.model.GoZeroTimeString
import com.tailscale.ipn.ui.model.IpnState
import com.tailscale.ipn.ui.model.Tailcfg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PeerRichInfoTest {
  @Test
  fun findPeerStatusForNodePrefersStableIdBeforeTransientKeys() {
    val peer = Tailcfg.Node(ID = 101, StableID = "stable-1", Key = "node-key-1")
    val keyOnlyMatch = IpnState.PeerStatus(ID = "other", NodeID = 999, PublicKey = "node-key-1")
    val stableMatch = IpnState.PeerStatus(ID = "stable-1", NodeID = 202, PublicKey = "other-key")
    val status = IpnState.Status(Peer = mapOf("k1" to keyOnlyMatch, "k2" to stableMatch))

    assertSame(stableMatch, findPeerStatusForNode(status, peer))
  }

  @Test
  fun findPeerStatusForNodeFallsBackToPublicKeyThenNodeId() {
    val peer = Tailcfg.Node(ID = 101, StableID = "stable-1", Key = "node-key-1")
    val keyMatch = IpnState.PeerStatus(PublicKey = "node-key-1")
    val nodeIdMatch = IpnState.PeerStatus(NodeID = 101)

    assertSame(
        keyMatch,
        findPeerStatusForNode(IpnState.Status(Peer = mapOf("k1" to keyMatch)), peer),
    )
    assertSame(
        nodeIdMatch,
        findPeerStatusForNode(IpnState.Status(Peer = mapOf("k1" to nodeIdMatch)), peer),
    )
  }

  @Test
  fun peerPathOnlyReportsKnownPeerPath() {
    assertEquals(PeerPath.Direct, peerPath(IpnState.PeerStatus(CurAddr = "1.2.3.4:1234")))
    assertEquals(PeerPath.Relay, peerPath(IpnState.PeerStatus(PeerRelay = "lhr")))
    assertNull(peerPath(IpnState.PeerStatus(Relay = "lhr")))
    assertNull(peerPath(null))
  }

  @Test
  fun formatCompactPeerBytesUsesHumanUnits() {
    assertEquals("999 B", formatCompactPeerBytes(999))
    assertEquals("31.4 KB", formatCompactPeerBytes(31_400))
    assertEquals("113.3 MB", formatCompactPeerBytes(113_300_000))
  }

  @Test
  fun parseGoTimestampMillisParsesRfc3339() {
    assertEquals(1_735_787_696_000L, parseGoTimestampMillis("2025-01-02T03:14:56Z"))
  }

  @Test
  fun parseGoTimestampMillisOmitsZeroAndInvalidTimes() {
    assertNull(parseGoTimestampMillis(null))
    assertNull(parseGoTimestampMillis(""))
    assertNull(parseGoTimestampMillis(GoZeroTimeString))
    assertNull(parseGoTimestampMillis("definitely-not-a-time"))
  }

  @Test
  fun pingSampleLatencyMsTreatsErrorsAndZeroAsFailures() {
    val success = Result.success(IpnState.PingResult(IP = "", Err = "", LatencySeconds = 0.012))
    val withError =
        Result.success(IpnState.PingResult(IP = "", Err = "timeout", LatencySeconds = 0.012))
    val zeroLatency = Result.success(IpnState.PingResult(IP = "", Err = "", LatencySeconds = 0.0))
    val failure = Result.failure<IpnState.PingResult>(IllegalStateException("boom"))

    assertEquals(12.0, pingSampleLatencyMs(success) ?: 0.0, 0.0001)
    assertNull(pingSampleLatencyMs(withError))
    assertNull(pingSampleLatencyMs(zeroLatency))
    assertNull(pingSampleLatencyMs(failure))
  }

  @Test
  fun summarizePeerPingSamplesCalculatesMixedSuccessStats() {
    val summary = summarizePeerPingSamples(listOf(10.0, null, 20.0, 14.0))

    requireNotNull(summary)
    assertEquals(10.0, summary.minMs, 0.0001)
    assertEquals(14.6667, summary.meanMs, 0.0001)
    assertEquals(20.0, summary.maxMs, 0.0001)
    assertEquals(8.0, requireNotNull(summary.variationMs), 0.0001)
    assertEquals(1, summary.failedCount)
  }

  @Test
  fun summarizePeerPingSamplesReturnsNullWhenAllAttemptsFail() {
    assertNull(summarizePeerPingSamples(listOf(null, null, null)))
  }

  @Test
  fun summarizePeerPingSamplesUsesUnavailableVariationForSingleSample() {
    val summary = summarizePeerPingSamples(listOf(18.5))

    requireNotNull(summary)
    assertEquals(18.5, summary.minMs, 0.0001)
    assertEquals(18.5, summary.meanMs, 0.0001)
    assertEquals(18.5, summary.maxMs, 0.0001)
    assertNull(summary.variationMs)
    assertEquals(0, summary.failedCount)
  }
}
