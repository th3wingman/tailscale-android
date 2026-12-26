// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JitDiagnosticsTest {
  @Test
  fun defaultsDoNotInferTransportOrTlsFromVpn() {
    val diagnostics = JitDiagnostics(vpn = true, network = "VPN")
    assertEquals("Unknown", diagnostics.transport)
    assertEquals("Unknown", diagnostics.tls)
    assertEquals("Unknown", diagnostics.address)
    assertEquals(0, diagnostics.port)
  }

  @Test
  fun verifiedSocketObservationsAreCheckedAndLocalOnly() {
    val observed = JitDiagnostics().observed(JitTransportObservation(
        "jit.example.ts.net", "100.64.0.1", 8443, "Direct tailnet", "TLSv1.3"))
    assertEquals("jit.example.ts.net", observed.host)
    assertEquals("100.64.0.1", observed.address)
    assertEquals(8443, observed.port)
    assertEquals("Direct tailnet", observed.transport)
    assertEquals("TLSv1.3", observed.tls)
    val text = diagnosticsText(JitState(diagnostics = observed))
    assertFalse(text.contains("jit.example.ts.net"))
    assertFalse(text.contains("100.64.0.1"))
    val invalid = observed.observed(JitTransportObservation(
        "https://invalid.example/secret", "bad\naddress", 443, "arbitrary", "arbitrary"))
    assertEquals("Unknown", invalid.host)
    assertEquals("Unknown", invalid.address)
    assertEquals("Unknown", invalid.transport)
    assertEquals(0, invalid.port)
    assertEquals("TLSv1.3", invalid.tls) // Last known successful TLS observation.
  }

  @Test
  fun poisonedStateCannotExpandTheExportBoundary() {
    val poison = "sensitive-marker https://example.invalid 192.0.2.1 user@example.invalid"
    val state = JitState(profileId = poison, account = poison, origin = poison,
        message = poison, renewalStatus = poison, syncError = poison, historyError = poison,
        pending = listOf(JitReview(id = poison, reason = poison)),
        diagnostics = JitDiagnostics(network = poison, transport = poison, host = poison,
            address = poison, tls = poison, lastError = poison, testResult = poison,
            port = 1234, retries = Int.MAX_VALUE, lastEventAt = -1,
            logs = List(1000) { poison } + JitDiagnosticEvent.TEST_OK.text))
    val exported = diagnosticsText(state)
    for (fragment in listOf("sensitive-marker", "https://", "example.invalid", "192.0.2.1", "@")) {
      assertFalse(fragment, exported.contains(fragment))
    }
    assertTrue(exported.length <= 8192)
    assertTrue(exported.contains("Retries: 9999"))
    assertTrue(exported.contains("Last event (UTC epoch seconds): Unknown"))
    assertTrue(exported.contains(JitDiagnosticEvent.TEST_OK.text))
  }

  @Test
  fun logsRemainBoundedAndContainOnlyFixedEntries() {
    var d = JitDiagnostics(logs = listOf("untrusted"))
    repeat(1000) { d = d.record(JitDiagnosticEvent.CHANGE_HINT, 1_800_000_000L) }
    assertEquals(JIT_LOG_LIMIT, d.logs.size)
    assertTrue(d.logs.all { it == "1800000000 ${JitDiagnosticEvent.CHANGE_HINT.text}" })
    val text = diagnosticsText(JitState(diagnostics = d))
    assertTrue(text.length < 8192)
    assertFalse(text.contains("untrusted"))
  }

  @Test
  fun failuresExposeOnlyCategoriesNotExceptionMessages() {
    val poison = "synthetic-sensitive-marker"
    val cases = listOf(
        UnknownHostException(poison) to "DNS failure",
        SocketTimeoutException(poison) to "Timeout",
        SSLException(poison) to "TLS failure",
        ConnectException(poison) to "Connection failed",
        IOException(poison) to "Read failed",
        HttpFailure(403) to "HTTP 4xx",
        HttpFailure(503) to "HTTP 5xx",
        IllegalArgumentException(poison) to "Invalid response")
    for ((error, expected) in cases) {
      assertEquals(expected, diagnosticFailure(error))
      val exported = diagnosticsText(JitState(diagnostics = JitDiagnostics(lastError = diagnosticFailure(error))))
      assertFalse(exported.contains(poison))
      assertTrue(exported.contains(expected))
    }
  }

  @Test
  fun diagnosticTimeIsUtcSecondsAndResultsAreAllowlisted() {
    val state = JitState(enabled = true, connected = true, lastSyncAt = 1_800_000_001,
        diagnostics = JitDiagnostics(network = "Wi-Fi", transport = "Public (Funnel)", tls = "TLSv1.2",
            lastEventAt = 1_800_000_000, testResult = "Connection successful."))
    val exported = diagnosticsText(state)
    assertTrue(exported.contains("Last sync (UTC epoch seconds): 1800000001"))
    assertTrue(exported.contains("Last event (UTC epoch seconds): 1800000000"))
    assertTrue(exported.contains("Test: Connection successful."))
  }
}
