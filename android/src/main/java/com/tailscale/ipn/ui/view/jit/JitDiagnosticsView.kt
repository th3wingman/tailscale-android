package com.tailscale.ipn.ui.view.jit

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.tailscale.ipn.jit.JitLink
import com.tailscale.ipn.jit.JitState

/** On-screen observations may include the endpoint; only the net layer's export is shared. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JitDiagnosticsPanel(s: JitState, now: Long) {
  val context = LocalContext.current
  val d = s.diagnostics
  var shareUnavailable by remember(s.profileId, s.account, s.origin) { mutableStateOf(false) }
  Card(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text("Connection diagnostics", style = MaterialTheme.typography.titleSmall)
      DiagnosticField("Listener", if (s.connected) "Connected" else "Not connected")
      DiagnosticField("Approval notifications", if (s.enabled) "Enabled" else "Disabled")
      DiagnosticField("Network", d.network)
      DiagnosticField("VPN", if (d.vpn) "On" else "Off")
      DiagnosticField("Transport", d.transport)
      DiagnosticField("Host", d.host)
      DiagnosticField("Address", d.address)
      DiagnosticField("Port", if (d.port > 0) d.port.toString() else "Unknown")
      DiagnosticField("Last successful TLS", d.tls)
      DiagnosticField("Last event", epochLabel(d.lastEventAt))
      DiagnosticField("Last pending sync", epochLabel(s.lastSyncAt))
      DiagnosticField("Retries", d.retries.toString())
      DiagnosticField("Pairing expires", epochLabel(s.expiresAt))
      DiagnosticField("Renewal", renewalLabel(s.expiresAt, now))
      s.renewalStatus?.let { DiagnosticField("Renewal status", it) }
      d.lastError?.let { DiagnosticField("Last connection error", it) }
      s.syncError?.let { DiagnosticField("Pending sync error", it) }
      s.historyError?.let { DiagnosticField("History sync error", it) }
      if (d.testing) CircularProgressIndicator()
      Text(
          if (d.testing) "Testing authenticated connection…" else d.testResult?.let { visible(it) } ?: "Connection not tested yet",
          style = MaterialTheme.typography.bodySmall,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
      )
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { JitLink.testConnection() }, enabled = s.profileId != null && !d.testing && !s.busy) {
          Text(if (d.testResult == null) "Test connection" else "Test again")
        }
        OutlinedButton(onClick = {
          shareUnavailable = try {
            // Never reconstruct an export from display fields: host/address/account stay on-screen.
            val send = Intent(Intent.ACTION_SEND).apply {
              type = "text/plain"
              putExtra(Intent.EXTRA_TEXT, JitLink.exportDiagnostics())
            }
            context.startActivity(Intent.createChooser(send, "Share sanitized diagnostics"))
            false
          } catch (_: ActivityNotFoundException) {
            true
          } catch (_: SecurityException) {
            true
          }
        }) { Text("Share sanitized diagnostics") }
      }
      Text("The connection test only reads status. Sharing opens Android's chooser with a sanitized summary; " +
          "it excludes endpoint, account, requests, credentials and certificate details.",
          style = MaterialTheme.typography.bodySmall)
      if (shareUnavailable) {
        Text("No sharing app is available. Choose another app or try again.",
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
      }
      Text("Recent diagnostic events (memory only)", style = MaterialTheme.typography.labelLarge)
      if (d.logs.isEmpty()) Text("No diagnostic events yet", style = MaterialTheme.typography.bodySmall)
      d.logs.forEach { Text(visible(it), style = MaterialTheme.typography.bodySmall) }
    }
  }
}

@Composable
private fun DiagnosticField(label: String, value: String) {
  Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(visible(value).ifBlank { "Unknown" }, style = MaterialTheme.typography.bodyMedium)
  }
}
