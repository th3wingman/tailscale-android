// JIT mobile approvals: native inbox + review. Talks only to JitLink (no network/auth here).
package com.tailscale.ipn.ui.view.jit

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import com.tailscale.ipn.jit.JitLink
import com.tailscale.ipn.jit.JitReview
import com.tailscale.ipn.jit.JitState

internal tailrec fun Context.findActivity(): Activity? =
    when (this) {
      is Activity -> this
      is ContextWrapper -> baseContext.findActivity()
      else -> null
    }

/** Home row. Approvals are separate from the VPN: they work with the VPN off once paired. */
@Composable
fun JitApprovalsEntry(onClick: () -> Unit) {
  val s by JitLink.state.collectAsState()
  val vpn = rememberVpnInfo()
  ListItem(
      modifier = Modifier.clickable(onClick = onClick),
      headlineContent = { Text("Access approvals") },
      overlineContent = { Text("Separate from the VPN") },
      supportingContent = {
        val who = vpn.label(s.profileId)?.let { "$it · " } ?: ""
        Text(who + statusText(s))
      },
      trailingContent = {
        if (s.approvalCount > 0)
            Badge(Modifier.semantics { contentDescription = "${s.approvalCount} requests to review" }) {
              Text(s.approvalCount.toString())
            }
      },
  )
}

internal fun connectionText(s: JitState): String = statusText(s)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApprovalsView(onBack: () -> Unit, onSettings: () -> Unit) {
  val s by JitLink.state.collectAsState()
  val activity = LocalContext.current.findActivity()
  val vpn = rememberVpnInfo()
  val reviewing = s.review != null || s.openId != null
  val wide = LocalConfiguration.current.screenWidthDp >= 720 && s.profileId != null

  LaunchedEffect(Unit) { JitLink.refresh() }
  BackHandler(enabled = reviewing) { JitLink.closeReview() }

  Scaffold(
      topBar = {
        TopAppBar(
            title = { Text(if (reviewing && !wide) "Review request" else "Access approvals") },
            navigationIcon = {
              IconButton(onClick = { if (reviewing && !wide) JitLink.closeReview() else onBack() }) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
              }
            },
            actions = {
              if (!reviewing || wide) {
                IconButton(onClick = { JitLink.refresh() }) {
                  Icon(Icons.Outlined.Refresh, contentDescription = "Refresh")
                }
                IconButton(onClick = onSettings) {
                  Icon(Icons.Outlined.Settings, contentDescription = "Approval settings")
                }
              }
            },
        )
      }
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize()) {
      if (s.busy) CircularProgressIndicator(Modifier.padding(8.dp).align(Alignment.CenterHorizontally))
      s.message?.let {
        Text(
            it,
            modifier =
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics {
                  liveRegion = LiveRegionMode.Polite
                },
            color = MaterialTheme.colorScheme.primary,
        )
      }
      val review = s.review
      when {
        wide ->
            Row(Modifier.fillMaxSize()) {
              Column(Modifier.width(360.dp).fillMaxHeight()) { Inbox(s, vpn, onSettings, review?.id) }
              VerticalDivider()
              Box(Modifier.weight(1f).fillMaxHeight()) {
                when {
                  review != null -> ReviewDetail(Modifier.fillMaxSize(), s, vpn, review, activity)
                  reviewing -> Loading(s)
                  else -> Text("Select a request to review.", modifier = Modifier.padding(24.dp))
                }
              }
            }
        reviewing -> if (review == null) Loading(s) else ReviewDetail(Modifier.weight(1f), s, vpn, review, activity)
        else -> Inbox(s, vpn, onSettings, null)
      }
    }
  }
}

@Composable
private fun Loading(s: JitState) {
  if (s.busy) {
    Text("Loading request…", modifier = Modifier.padding(16.dp))
    return
  }
  // Nothing loaded and nothing in flight: the request was resolved or withdrawn (for example
  // decided on another device). Never re-open it automatically.
  Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(
        "This request is no longer pending. It may have been decided or cancelled elsewhere.",
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    Button(onClick = { JitLink.closeReview() }) { Text("Back to requests") }
  }
}

@Composable
private fun ColumnScope.Inbox(s: JitState, vpn: VpnInfo, onSettings: () -> Unit, selectedId: String?) {
  if (s.profileId == null) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Text("Pair this device with a Tailscale profile to approve access requests. Pairing needs the VPN on for that profile; approving afterwards does not.")
      Button(onClick = onSettings) { Text("Set up") }
    }
    return
  }
  Text(
      "${vpn.label(s.profileId) ?: "Paired profile"} · ${statusText(s)}",
      style = MaterialTheme.typography.labelMedium,
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
  )
  if (s.pending.isEmpty()) {
    Text("No pending requests", modifier = Modifier.padding(16.dp))
  } else {
    LazyColumn(Modifier.weight(1f, fill = false)) {
      items(s.pending, key = { it.id }) { r -> RequestCard(r, r.id == selectedId) }
    }
  }
  HistoryLink(s, vpn)
}

/** History and revoke live on the private JIT dashboard; no link is offered, guidance only. */
@Composable
private fun HistoryLink(s: JitState, vpn: VpnInfo) {
  val tail = vpn.label(s.profileId)?.let { " ($it)" } ?: ""
  Text(
      "To view history or revoke access, connect to the paired tailnet$tail and open JIT → My requests.",
      style = MaterialTheme.typography.bodySmall,
      modifier = Modifier.padding(16.dp),
  )
}

@Composable
private fun RequestCard(r: JitReview, selected: Boolean) {
  val access = remember(r.access) { parseAccess(r.access) }
  val timing = remember(r.duration) { parseTiming(r.duration) }
  val device = remember(r.originDevice) { parseDevice(r.originDevice) }
  val (shown, more) = remember(access) { summaryGrants(access, 3) }
  Card(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clickable { JitLink.open(r.id) },
      colors =
          CardDefaults.cardColors(
              containerColor =
                  if (selected) MaterialTheme.colorScheme.secondaryContainer
                  else MaterialTheme.colorScheme.surfaceVariant),
  ) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
      Row(verticalAlignment = Alignment.Top) {
        Text(
            visible(access.flow ?: "Access request"),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        votes(r)?.let {
          Text(it, style = MaterialTheme.typography.labelMedium,
              modifier = Modifier.semantics { contentDescription = "$it approvals" })
        }
      }
      ownRequestLabel(r.canCancel, r.canApprove)?.let {
        Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
      }
      Text(whoLine(r.requester, device), style = MaterialTheme.typography.bodyMedium)
      shown.forEach { g -> Text(grantAnnotated(g), style = MaterialTheme.typography.bodySmall) }
      if (more > 0) {
        Text("+$more more grants, open to see all", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary)
      }
      Text(timeLine(timing, r.duration, r.expiresAt), style = MaterialTheme.typography.labelMedium)
    }
  }
}

private fun votes(r: JitReview): String? =
    if (r.votesHave != null && r.votesNeed != null) "${r.votesHave}/${r.votesNeed}" else null

private fun grantAnnotated(g: GrantLine) = buildAnnotatedString {
  withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(grantLabel(g.kind)) }
  append(": ")
  append(grantText(g))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewDetail(modifier: Modifier, s: JitState, vpn: VpnInfo, r: JitReview, activity: Activity?) {
  val canAct = !s.busy && !r.stale && activity != null
  var declining by remember(r.id, r.digest) { mutableStateOf(false) }
  var cancelling by remember(r.id, r.digest) { mutableStateOf(false) }
  var note by remember(r.id, r.digest) { mutableStateOf("") }
  var details by rememberSaveable(r.id) { mutableStateOf(false) }
  val access = remember(r.access) { parseAccess(r.access) }
  val timing = remember(r.duration) { parseTiming(r.duration) }
  val device = remember(r.originDevice) { parseDevice(r.originDevice) }
  // Fresh scroll position per request/version so the flow and grants are seen first.
  val scroll = rememberSaveable(r.id, r.digest, saver = ScrollState.Saver) { ScrollState(0) }
  Column(modifier.widthIn(max = 720.dp)) {
    SelectionContainer(Modifier.weight(1f)) {
      Column(
          Modifier.verticalScroll(scroll).padding(horizontal = 12.dp, vertical = 8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (r.stale) {
          Text(
              "This request changed or was resolved, possibly on another device. Refresh before acting.",
              color = MaterialTheme.colorScheme.error,
              modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
          )
        }
        // Title: flow, who and where from, then one wrapping status line.
        Section {
          Text(visible(access.flow ?: "(flow not given)"), style = MaterialTheme.typography.titleMedium)
          ownRequestLabel(r.canCancel, r.canApprove)?.let {
            Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
          }
          Text(whoLine(r.requester, device), style = MaterialTheme.typography.bodyLarge)
          FlowRow(
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              verticalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            reviewMeta(r.votesHave, r.votesNeed, r.status, vpn.label(s.profileId)).forEach {
              Text(it, style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
          }
        }
        // Exactly what is granted. Never truncated.
        Section {
          Text("Grants", style = MaterialTheme.typography.labelLarge)
          val grants = access.grants
          if (grants.isEmpty()) Text("None listed by the server.", style = MaterialTheme.typography.bodyMedium)
          grants.forEach { g ->
            Text(grantAnnotated(g), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics(mergeDescendants = true) {})
          }
        }
        // Length and deadline inline; extra lines only when the server gives a window or a cut length.
        Section {
          Text(timeLine(timing, r.duration, r.expiresAt), style = MaterialTheme.typography.bodyLarge)
          if (timing.start != null && timing.end != null) {
            Text("Window: ${localTime(timing.start)} to ${localTime(timing.end)}", style = MaterialTheme.typography.bodyMedium)
          }
          if (timing.requested != null && timing.requested != timing.granted) {
            Text("Requested ${humanDuration(timing.requested) ?: visible(timing.requested)}, shorter granted",
                style = MaterialTheme.typography.bodyMedium)
          }
          Text(
              "Reason: " + reasonText(r.reason),
              style = MaterialTheme.typography.bodyMedium,
          )
        }
        TextButton(onClick = { details = !details }, modifier = Modifier.heightIn(min = 48.dp)) {
          Text(if (details) "Hide technical details" else "Technical details")
        }
        if (details) {
          Section {
            Field("Request ID", visible(r.id))
            Field("Reason (exact)", visible(r.reason))
            Field("Instance", visible(r.instance))
            Field("Origin device (exact text)", visible(r.originDevice))
            Field("Access text (exact)", visible(r.access))
            Field("Duration text (exact)", visible(r.duration))
            Field("Deadline (exact, from server)", visible(r.expiresAt))
            Field("Status (exact)", visible(r.status))
            Text(
                "Control and invisible characters are shown as \\uXXXX; nothing else is changed.",
                style = MaterialTheme.typography.bodySmall,
            )
          }
        }
        // Actions come after the full request, inside the scroll; never pinned above unread content.
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          if (declining && r.canDecline) {
            val error = noteError(note)
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Reason for declining (shown to requester)") },
                isError = note.isNotEmpty() && error != null,
                supportingText = { if (note.isNotEmpty() && error != null) Text(error) },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Button(
                  onClick = { activity?.let { JitLink.decide(it, r, false, note) } },
                  enabled = canAct && error == null,
                  modifier = Modifier.heightIn(min = 48.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
              ) {
                Text("Confirm decline")
              }
              OutlinedButton(onClick = { declining = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Don't decline")
              }
            }
          }
          if (cancelling && r.canCancel) {
            Text(
                "Cancel this request? It will be withdrawn and no access will be granted.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Button(
                  onClick = { activity?.let { JitLink.cancel(it, r) } },
                  enabled = canAct,
                  modifier = Modifier.heightIn(min = 48.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
              ) {
                Text("Confirm cancel request")
              }
              OutlinedButton(onClick = { cancelling = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Keep request")
              }
            }
          }
          FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
              modifier = Modifier.fillMaxWidth(),
          ) {
            if (r.canApprove) {
              Button(
                  onClick = { activity?.let { JitLink.decide(it, r, true) } },
                  enabled = canAct && r.canApprove,
                  modifier = Modifier.heightIn(min = 48.dp),
              ) {
                Text("Approve")
              }
            }
            if (r.canDecline) {
              OutlinedButton(
                  onClick = { declining = true; cancelling = false },
                  enabled = canAct && !declining,
                  modifier = Modifier.heightIn(min = 48.dp),
                  colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
              ) {
                Text("Decline")
              }
            }
            if (r.canCancel) {
              OutlinedButton(
                  onClick = { cancelling = true; declining = false },
                  enabled = canAct && !cancelling,
                  modifier = Modifier.heightIn(min = 48.dp),
                  colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
              ) {
                Text("Cancel request")
              }
            }
            if (r.stale) {
              OutlinedButton(onClick = { JitLink.open(r.id) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Refresh")
              }
            }
          }
          if (!r.canDecline && !r.canCancel) {
            Text(SAME_ACCOUNT_NOTE, style = MaterialTheme.typography.bodySmall)
          }
          if (!r.canApprove && !r.canDecline && !r.canCancel && !r.stale) {
            Text("You can't act on this request.", style = MaterialTheme.typography.bodySmall)
          }
          Text(
              "Needs ${s.authPolicy.description}. Works with the VPN off.",
              style = MaterialTheme.typography.bodySmall,
          )
        }
      }
    }
  }
}

@Composable
private fun Section(content: @Composable ColumnScope.() -> Unit) {
  Card(
      modifier = Modifier.fillMaxWidth(),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
  ) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
  }
}

@Composable
private fun Field(label: String, value: String) {
  Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value.ifBlank { "—" }, style = MaterialTheme.typography.bodyMedium)
  }
}

/** Contract v1.1: nonblank single line, 1-500 UTF-8 bytes, no control chars, no edge whitespace. */
internal fun noteError(n: String): String? =
    when {
      n.isEmpty() -> "Required"
      n != n.trim() -> "No leading or trailing spaces"
      n.any { Character.isISOControl(it) } -> "Single line, no control characters"
      n.toByteArray(Charsets.UTF_8).size > 500 -> "Too long (500 bytes max)"
      else -> null
    }
