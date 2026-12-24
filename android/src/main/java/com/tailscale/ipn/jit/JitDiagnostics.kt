// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal const val JIT_LOG_LIMIT = 40
internal enum class JitDiagnosticEvent(val text: String) {
  NETWORK_CHANGED("Network changed"),
  NETWORK_UNKNOWN("Network observation unavailable"),
  STREAM_CONNECTED("Listener connected"),
  STREAM_DISCONNECTED("Listener disconnected"),
  STREAM_RETRY("Listener retry scheduled"),
  CHANGE_HINT("Change hint received"),
  SYNC_OK("Inbox synchronized"),
  SYNC_FAILED("Inbox synchronization failed"),
  HISTORY_OK("History synchronized"),
  HISTORY_FAILED("History synchronization failed"),
  TEST_OK("Connection test succeeded"),
  TEST_FAILED("Connection test failed"),
  TRANSPORT_FAILED("Transport read or connection failed"),
}

internal val jitNetworks = setOf("Unknown", "Unavailable", "Wi-Fi", "Cellular", "Ethernet", "VPN", "Other")
internal val jitTransports = setOf("Unknown", "Direct tailnet", "Public (Funnel)", "Proxy")
internal val jitTlsVersions = setOf("Unknown", "TLSv1.2", "TLSv1.3")
internal val jitDiagnosticErrors = setOf(
    "Inbox unavailable", "Secure connection failed", "History unavailable", "Connection test failed",
    "Listener unavailable", "Authentication rejected", "DNS failure", "Timeout", "TLS failure",
    "Connection failed", "Network unreachable", "Read failed", "HTTP 3xx", "HTTP 4xx", "HTTP 5xx",
    "Invalid response", "Request failed")
internal val jitTestResults = setOf("Connection successful.", "Connection test failed. Refresh to retry.")

internal fun diagnosticFailure(error: Throwable): String = when (error) {
  is HttpFailure -> when (error.status) {
    in 300..399 -> "HTTP 3xx"
    in 400..499 -> "HTTP 4xx"
    in 500..599 -> "HTTP 5xx"
    else -> "Request failed"
  }
  is UnknownHostException -> "DNS failure"
  is SSLException -> "TLS failure"
  is InterruptedIOException -> "Timeout"
  is NoRouteToHostException -> "Network unreachable"
  is ConnectException -> "Connection failed"
  is IOException -> "Read failed"
  is IllegalArgumentException, is IllegalStateException -> "Invalid response"
  else -> "Request failed"
}

private fun safeLog(line: String): Boolean {
  if (JitDiagnosticEvent.entries.any { it.text == line }) return true
  val parts = line.split(' ', limit = 2)
  val timestamp = parts.firstOrNull()?.toLongOrNull() ?: return false
  return timestamp in 0..(Long.MAX_VALUE / 1000) && parts.size == 2 &&
      JitDiagnosticEvent.entries.any { it.text == parts[1] } && parts[0] == timestamp.toString()
}

internal fun JitDiagnostics.record(event: JitDiagnosticEvent, at: Long = now()): JitDiagnostics = copy(
    logs = (logs.filter(::safeLog) + "${at.coerceIn(0, Long.MAX_VALUE / 1000)} ${event.text}")
        .takeLast(JIT_LOG_LIMIT))

// Never export user-visible host/address/account/renewal messages or exceptions.
// Re-allowlist even typed state so a future caller cannot accidentally expand this boundary.
internal fun diagnosticsText(state: JitState): String {
  val d = state.diagnostics
  fun String.allowed(values: Set<String>) = takeIf { it in values } ?: "Unknown"
  fun Long?.epoch() = this?.takeIf { it in 0..(Long.MAX_VALUE / 1000) }?.toString() ?: "Unknown"
  return buildString {
    appendLine("Access approvals diagnostics")
    appendLine("Network: ${d.network.allowed(jitNetworks)}")
    appendLine("VPN observed: ${d.vpn}")
    appendLine("Transport: ${d.transport.allowed(jitTransports)}")
    appendLine("Port: ${if (d.port == 8443) 8443 else 0}")
    appendLine("Last successful TLS: ${d.tls.allowed(jitTlsVersions)}")
    appendLine("Listener enabled: ${state.enabled}")
    appendLine("Listener connected: ${state.connected}")
    appendLine("Last sync (UTC epoch seconds): ${state.lastSyncAt.epoch()}")
    appendLine("Last event (UTC epoch seconds): ${d.lastEventAt.epoch()}")
    appendLine("Retries: ${d.retries.coerceIn(0, 9999)}")
    appendLine("Last error: ${d.lastError?.takeIf { it in jitDiagnosticErrors } ?: "None"}")
    appendLine("Testing: ${d.testing}")
    appendLine("Test: ${d.testResult?.takeIf { it in jitTestResults } ?: "Not run"}")
    appendLine("Recent events:")
    d.logs.filter(::safeLog)
        .takeLast(JIT_LOG_LIMIT).forEach { appendLine(it) }
  }.take(8192)
}

internal data class JitTransportObservation(
    val host: String,
    val address: String,
    val port: Int,
    val transport: String,
    val tls: String,
)

internal fun JitDiagnostics.observed(value: JitTransportObservation): JitDiagnostics = copy(
    // A validated paired DNS name and the actual connected socket, for local display only.
    host = value.host.takeIf { it.matches(Regex("[a-z0-9.-]{1,253}")) } ?: "Unknown",
    address = value.address.takeIf { it.matches(Regex("[0-9a-fA-F:.]{1,64}")) } ?: "Unknown",
    port = value.port.takeIf { it == 8443 } ?: 0,
    transport = value.transport.takeIf { it in jitTransports } ?: "Unknown",
    tls = value.tls.takeIf { it in jitTlsVersions && it != "Unknown" } ?: tls,
)
