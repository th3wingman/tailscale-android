// JIT approvals settings: profile selector, pair/unpair, notifications, status.
package com.tailscale.ipn.ui.view.jit

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.tailscale.ipn.jit.Alerts
import com.tailscale.ipn.jit.JitLink
import java.text.DateFormat
import java.util.Date
import java.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JitSettingsView(onBack: () -> Unit) {
  val s by JitLink.state.collectAsState()
  val ctx = LocalContext.current
  val activity = ctx.findActivity()

  // Read-only profile list; never switches the active VPN profile.
  val vpn = rememberVpnInfo()
  val profiles = vpn.profiles
  var selected by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(vpn.currentId) { if (selected == null) selected = vpn.currentId }
  val target = s.profileId ?: selected
  val vpnOk = vpn.onFor(target)

  // The paste field are deliberately not saved across recreation.
  var pasted by remember { mutableStateOf("") }
  var unpairAsk by remember { mutableStateOf(false) }
  var notifMsg by remember { mutableStateOf<String?>(null) }
  var showDiagnostics by remember(s.profileId, s.account, s.origin) { mutableStateOf(false) }

  val notif =
      rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) JitLink.setEnabled(true) else notifMsg = "Notification permission is needed for alerts."
      }

  fun enable(on: Boolean) {
    notifMsg = null
    if (!on) return JitLink.setEnabled(false)
    if (Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
      notif.launch(Manifest.permission.POST_NOTIFICATIONS)
    } else JitLink.setEnabled(true)
  }

  Scaffold(
      topBar = {
        TopAppBar(
            title = { Text("Approval settings") },
            navigationIcon = {
              IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
              }
            },
        )
      }
  ) { padding ->
    Column(
        Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp).widthIn(max = 640.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text("Approvals: ${statusText(s)}", style = MaterialTheme.typography.titleSmall)
      Text(
          "Access approvals are separate from the VPN. Once paired they work with the VPN off.",
          style = MaterialTheme.typography.bodySmall,
      )
      if (s.profileId != null) vpn.label(s.profileId)?.let { Text("Paired profile: $it") }
      s.account?.let { Text("Account: $it") }
      if (s.profileId != null) {
        Text("Each approval or decline requires ${s.authPolicy.description}.")
        s.expiresAt?.let { Text("Pairing expires: ${DateFormat.getDateTimeInstance().format(Date(it * 1000))}") }
        Text(renewalLabel(s.expiresAt, Instant.now().epochSecond), style = MaterialTheme.typography.bodySmall)
        s.renewalStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text("Renewal runs automatically near expiry, including with the VPN and approval notifications off.",
            style = MaterialTheme.typography.bodySmall)
      }
      if (s.enabled && s.notificationsPaused) {
        Text(
            "Notifications are paused on the JIT dashboard. Resume them there; they can't be changed here.",
            style = MaterialTheme.typography.bodySmall,
        )
      }
      (s.message ?: notifMsg)?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
      Text("Last synced: ${epochLabel(s.lastSyncAt)}", style = MaterialTheme.typography.bodySmall)
      OutlinedButton(onClick = { showDiagnostics = !showDiagnostics }) {
        Text(if (showDiagnostics) "Hide connection diagnostics" else "Connection diagnostics")
      }
      if (showDiagnostics) JitDiagnosticsPanel(s, Instant.now().epochSecond)

      HorizontalDivider()
      Text("Tailscale profile", style = MaterialTheme.typography.titleSmall)
      if (s.profileId != null) {
        Text(
            "Paired profile is fixed. Switching the active VPN profile does not change it.",
            style = MaterialTheme.typography.bodySmall,
        )
      }
      profiles.forEach { p ->
        val label = p.NetworkProfile?.tailnetNameForDisplay()?.takeIf { it.isNotBlank() } ?: p.Name
        Row(
            Modifier.fillMaxWidth()
                .clickable(enabled = s.profileId == null) { selected = p.ID },
            verticalAlignment = Alignment.CenterVertically,
        ) {
          RadioButton(selected = target == p.ID, onClick = null, enabled = s.profileId == null)
          Text(label, modifier = Modifier.padding(start = 8.dp))
        }
      }

      if (s.profileId == null) {
        HorizontalDivider()
        Text("Pair", style = MaterialTheme.typography.titleSmall)
        Text(
            "1. Turn the VPN on for the profile selected above (this app won't switch it for you).\n" +
                "2. On the private JIT page open Mobile settings and copy the pairing JSON.\n" +
                "3. Paste it here and confirm with Android security. You can turn the VPN off after pairing.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (target != null && !vpnOk) {
          Text(
              "The VPN is not on for this profile, so pairing is disabled.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
          )
        }
        OutlinedTextField(
            value = pasted,
            onValueChange = { pasted = it },
            label = { Text("Pairing JSON") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            onClick = {
              target?.let { JitLink.pair(it, pasted.trim()) }
              pasted = ""
            },
            enabled = target != null && vpnOk && pasted.isNotBlank() && !s.busy,
        ) {
          Text("Pair")
        }
      } else {
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text("Approval notifications", Modifier.weight(1f))
          Switch(
              checked = s.enabled,
              onCheckedChange = ::enable,
              modifier = Modifier.semantics { contentDescription = "Approval notifications" },
          )
        }
        Text(
            "Receive request alerts even with the VPN off. Android requires a listener status " +
                "notification. On some devices you can’t swipe it away.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "To mute only the status, change “Approval listener”. Leave “Access approvals” " +
                "and app notifications on for request alerts.",
            style = MaterialTheme.typography.bodySmall,
        )
        var statusSettingsUnavailable by remember { mutableStateOf(false) }
        OutlinedButton(onClick = {
          statusSettingsUnavailable = try {
            ctx.startActivity(Alerts.statusSettings(ctx))
            false
          } catch (_: android.content.ActivityNotFoundException) {
            true
          } catch (_: SecurityException) {
            true
          }
        }) { Text("Listener status notification settings") }
        if (statusSettingsUnavailable) {
          Text("Open this app’s notifications in Android Settings and select “Approval listener”.",
              style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider()
        OutlinedButton(onClick = { unpairAsk = true }) { Text("Unpair") }
      }
      Spacer()
    }
  }

  s.pairPreview?.let { preview ->
    AlertDialog(
        onDismissRequest = { JitLink.cancelPair() },
        title = { Text("Pair this device?") },
        text = { Text(preview) },
        confirmButton = {
          TextButton(onClick = { activity?.let { JitLink.confirmPair(it) } }) { Text("Pair") }
        },
        dismissButton = { TextButton(onClick = { JitLink.cancelPair() }) { Text("Cancel") } },
    )
  }
  if (unpairAsk) {
    AlertDialog(
        onDismissRequest = { unpairAsk = false },
        title = { Text("Unpair?") },
        text = { Text("This device will stop receiving and approving requests.") },
        confirmButton = {
          TextButton(onClick = { unpairAsk = false; JitLink.unpair() }) { Text("Unpair") }
        },
        dismissButton = { TextButton(onClick = { unpairAsk = false }) { Text("Cancel") } },
    )
  }
}

@Composable private fun Spacer() = androidx.compose.foundation.layout.Spacer(Modifier.height(24.dp))
