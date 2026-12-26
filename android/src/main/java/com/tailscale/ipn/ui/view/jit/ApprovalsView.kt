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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import java.time.Instant
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import com.tailscale.ipn.jit.JitLink
import com.tailscale.ipn.jit.JitReview
import com.tailscale.ipn.jit.JitState
import com.tailscale.ipn.jit.declineNoteError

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

  var historyTab by remember(s.profileId, s.account, s.origin) { mutableStateOf(false) }
  var pendingQuery by remember(s.profileId, s.account, s.origin) { mutableStateOf("") }
  var pendingFilter by remember(s.profileId, s.account, s.origin) { mutableStateOf(PendingFilter.All) }
  var historyQuery by remember(s.profileId, s.account, s.origin) { mutableStateOf("") }
  var historyFilter by remember(s.profileId, s.account, s.origin) { mutableStateOf(HistoryFilter.All) }
  var historyId by remember(s.profileId, s.account, s.origin) { mutableStateOf<String?>(null) }
  val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
  val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
  val showHistory = historyTab && !reviewing && s.profileId != null
  val historyVisible = showHistory && resumed
  var now by remember { mutableLongStateOf(Instant.now().epochSecond) }
  LaunchedEffect(resumed) {
    while (resumed) {
      now = Instant.now().epochSecond
      delay(1_000)
    }
  }
  LifecycleResumeEffect(s.profileId) {
    if (s.profileId != null) JitLink.refresh()
    onPauseOrDispose { }
  }
  DisposableEffect(historyVisible, s.profileId, s.account, s.origin) {
    if (historyVisible) JitLink.historyVisible(true)
    onDispose { if (historyVisible) JitLink.historyVisible(false) }
  }
  LaunchedEffect(historyVisible) {
    if (!historyVisible) { historyId = null; historyQuery = "" }
  }
  val history = if (historyVisible) historyRows(s.history, historyQuery, historyFilter, now) else emptyList()
  val historyEntry = history.firstOrNull { it.id == historyId }
  val historyDetail = showHistory && historyEntry != null
  BackHandler(enabled = reviewing || historyDetail) {
    if (reviewing) JitLink.closeReview() else historyId = null
  }

  Scaffold(
      topBar = {
        TopAppBar(
            title = { Text(when {
              reviewing && !wide -> "Review request"
              historyDetail && !wide -> "History details"
              else -> "Access approvals"
            }) },
            navigationIcon = {
              IconButton(onClick = {
                when {
                  reviewing && !wide -> JitLink.closeReview()
                  historyDetail && !wide -> historyId = null
                  else -> onBack()
                }
              }) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
              }
            },
            actions = {
              if (!reviewing || wide) {
                IconButton(
                    onClick = { if (showHistory) JitLink.refreshHistory() else JitLink.refresh() },
                    enabled = s.profileId != null && !(if (showHistory) s.historyLoading else s.refreshing),
                ) {
                  Icon(Icons.Outlined.Refresh, contentDescription = if (showHistory) "Refresh history" else "Refresh pending requests")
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
      if (s.busy || (if (showHistory) s.historyLoading else s.refreshing)) {
        CircularProgressIndicator(Modifier.padding(8.dp).height(24.dp).width(24.dp)
            .align(Alignment.CenterHorizontally).semantics { contentDescription = "Loading approvals" })
      }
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
      if (showHistory) {
        Text(
            "Paired account: ${visible(s.account?.takeIf { it.isNotBlank() } ?: "Unknown")}. " +
                "History is independent of the active VPN profile.",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
      }
      if (historyDetail && !wide) SyncStatus(s, history = true)
      if (s.profileId != null && (!reviewing || wide)) {
        PrimaryTabRow(selectedTabIndex = if (showHistory) 1 else 0) {
          Tab(selected = !showHistory, onClick = { historyTab = false; historyId = null }, text = { Text("Pending") })
          Tab(selected = showHistory, onClick = { JitLink.closeReview(); historyTab = true }, text = { Text("History") })
        }
      }
      val review = s.review
      val listPane: @Composable ColumnScope.() -> Unit = {
        PullToRefreshBox(
            isRefreshing = if (showHistory) s.historyLoading else s.refreshing,
            onRefresh = { if (s.profileId != null) {
              if (showHistory) JitLink.refreshHistory() else JitLink.refresh()
            } }, modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
          Column(Modifier.fillMaxSize()) {
            if (showHistory) {
              HistoryList(s, history, historyId, { historyId = it }, historyQuery, { historyQuery = it },
                  historyFilter, { historyFilter = it }, now)
            } else {
              Inbox(s, vpn, onSettings, review?.id, pendingQuery, { pendingQuery = it },
                  pendingFilter, { pendingFilter = it })
            }
          }
        }
      }
      when {
        wide -> Row(Modifier.weight(1f).fillMaxWidth()) {
          Column(Modifier.width(360.dp).fillMaxHeight(), content = listPane)
          VerticalDivider()
          Box(Modifier.weight(1f).fillMaxHeight()) {
            when {
              showHistory && historyEntry != null -> HistoryDetail(historyEntry, now)
              showHistory -> Text("Select a history entry.", Modifier.padding(24.dp))
              review != null -> ReviewDetail(Modifier.fillMaxSize(), s, vpn, review, activity, now)
              reviewing -> Loading(s)
              else -> Text("Select a request to review.", Modifier.padding(24.dp))
            }
          }
        }
        reviewing -> if (review == null) Loading(s) else ReviewDetail(Modifier.weight(1f), s, vpn, review, activity, now)
        showHistory && historyEntry != null -> HistoryDetail(historyEntry, now, Modifier.weight(1f))
        else -> listPane()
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
private fun ColumnScope.Inbox(
    s: JitState, vpn: VpnInfo, onSettings: () -> Unit, selectedId: String?,
    query: String, onQuery: (String) -> Unit, filter: PendingFilter, onFilter: (PendingFilter) -> Unit,
) {
  if (s.profileId == null) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Text("Pair this device with a Tailscale profile to approve access requests. Pairing needs the VPN on for that profile; approving afterwards does not.")
      Button(onClick = onSettings) { Text("Set up") }
    }
    return
  }
  val rows = s.pending.filter { pendingMatches(it, query, filter) }
  LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
    item {
      Text(
          "${vpn.label(s.profileId) ?: "Paired profile"} · ${statusText(s)}",
          style = MaterialTheme.typography.labelMedium,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
      )
      ListFilters(query, onQuery, "Search pending requests", PendingFilter.entries, filter, onFilter) { it.label }
      SyncStatus(s, history = false)
      if (rows.isEmpty()) {
        Text(when {
          s.refreshing -> "Loading pending requests…"
          s.syncError != null -> "Pending requests could not be refreshed. Retry when connected."
          query.isNotBlank() || filter != PendingFilter.All -> "No pending requests match these filters."
          else -> "No pending requests"
        }, modifier = Modifier.padding(16.dp))
      }
    }
    items(rows, key = { it.id }) { r -> RequestCard(r, r.id == selectedId) }
  }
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
private fun ReviewDetail(modifier: Modifier, s: JitState, vpn: VpnInfo, r: JitReview, activity: Activity?, now: Long) {
  val expired = pendingExpired(r, now)
  val canAct = !s.busy && !s.submitting && !r.stale && !expired && activity != null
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
        if (r.stale || expired) {
          Text(
              if (expired) "This request expired or its deadline is unavailable. Refresh before acting."
              else "This request changed or was resolved, possibly on another device. Refresh before acting.",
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
            val error = declineNoteError(note)
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Reason for declining (shown to requester)") },
                isError = note.isNotEmpty() && error != null,
                supportingText = { if (note.isNotEmpty() && error != null) Text(error) },
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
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
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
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
            if (r.stale || expired) {
              OutlinedButton(onClick = { JitLink.open(r.id) }, enabled = !s.busy && !s.submitting,
                  modifier = Modifier.heightIn(min = 48.dp)) {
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
