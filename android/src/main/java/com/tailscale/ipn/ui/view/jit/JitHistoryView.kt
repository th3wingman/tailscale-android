package com.tailscale.ipn.ui.view.jit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tailscale.ipn.jit.JitHistoryEntry
import com.tailscale.ipn.jit.JitLink
import com.tailscale.ipn.jit.JitState

@Composable
internal fun <T> ListFilters(
    query: String, onQuery: (String) -> Unit, label: String,
    filters: List<T>, selected: T, onFilter: (T) -> Unit, filterLabel: (T) -> String,
) {
  OutlinedTextField(
      value = query, onValueChange = onQuery, label = { Text(label) }, singleLine = true,
      modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
      trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { onQuery("") }) { Text("Clear") } },
  )
  Row(
      Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    filters.forEach { filter ->
      FilterChip(selected = selected == filter, onClick = { onFilter(filter) },
          label = { Text(filterLabel(filter)) })
    }
  }
}

@Composable
internal fun SyncStatus(s: JitState, history: Boolean) {
  val loading = if (history) s.historyLoading else s.refreshing
  val error = if (history) s.historyError else s.syncError
  Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
    Text(
        when {
          loading -> if (history) "Refreshing history…" else "Refreshing pending requests…"
          error != null -> if (history) "History unavailable: ${visible(error)}" else "Sync failed: ${visible(error)}"
          history -> "History up to date · last 24 hours · read-only"
          s.lastSyncAt != null -> "Last synced ${epochLabel(s.lastSyncAt)}"
          else -> "Not synced yet"
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    if (error != null) {
      TextButton(enabled = !loading && s.profileId != null,
          onClick = { if (history) JitLink.refreshHistory() else JitLink.refresh() }) { Text("Retry") }
    }
  }
}

@Composable
internal fun ColumnScope.HistoryList(
    s: JitState, rows: List<JitHistoryEntry>, selectedId: String?, onSelect: (String) -> Unit,
    query: String, onQuery: (String) -> Unit, filter: HistoryFilter, onFilter: (HistoryFilter) -> Unit,
    now: Long,
) {
  // All states are inside a lazy list so pull-to-refresh also works for empty/error responses.
  LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
    item {
      ListFilters(query, onQuery, "Search history", HistoryFilter.entries, filter, onFilter) { it.label }
      SyncStatus(s, history = true)
      if (s.historyTruncated) {
        Text("Showing the newest available history only; older entries were omitted.",
            Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
      }
      if (rows.isEmpty()) {
        Text(
            when {
              s.historyLoading -> "Loading history…"
              s.historyError != null -> "History could not be loaded. Retry when connected."
              query.isNotBlank() || filter != HistoryFilter.All -> "No history matches these filters."
              else -> "No activity in the last 24 hours."
            }, Modifier.padding(16.dp),
        )
      }
    }
    items(rows, key = { it.id }) { entry ->
      Card(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
              .semantics { selected = entry.id == selectedId }
              .clickable(onClickLabel = "View history details") { onSelect(entry.id) },
          colors = CardDefaults.cardColors(containerColor =
              if (entry.id == selectedId) MaterialTheme.colorScheme.secondaryContainer
              else MaterialTheme.colorScheme.surfaceVariant),
      ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
          Text(visible(entry.workflow).ifBlank { "Access request" }, style = MaterialTheme.typography.titleSmall)
          if (entry.access.isNotBlank() && entry.access != entry.workflow) {
            Text("Access: ${visible(entry.access)}", style = MaterialTheme.typography.bodyMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          val duration = humanDuration(entry.duration) ?: visible(entry.duration)
          Text("Requested by ${visible(entry.requester)} · $duration",
              style = MaterialTheme.typography.bodySmall)
          entry.context?.let { context ->
            if (context.reason.isNotBlank()) {
              Text("Reason: ${visible(context.reason)}", style = MaterialTheme.typography.bodyMedium,
                  maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            context.notes.lastOrNull()?.let { note ->
              val label = if (note.declined) "Decline reason" else "Approval note"
              Text("$label: ${visible(note.text)}", style = MaterialTheme.typography.bodySmall,
                  maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
          }
          Text("${historyStatus(entry)} · ${epochLabel(entry.at)}", style = MaterialTheme.typography.labelMedium)
          if (entry.actor.isNotBlank()) Text("By ${visible(entry.actor)}", style = MaterialTheme.typography.bodySmall)
          Text(historyAccessState(entry, now), style = MaterialTheme.typography.bodySmall)
          Text("View details", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
      }
    }
    item {
      Text("To revoke access, connect to the paired tailnet and open JIT → My requests.",
          Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
    }
  }
}

@Composable
internal fun HistoryDetail(entry: JitHistoryEntry, now: Long, modifier: Modifier = Modifier) {
  val scroll = remember(entry.id) { ScrollState(0) }
  SelectionContainer(modifier.fillMaxSize()) {
    Column(
        Modifier.widthIn(max = 720.dp).verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(visible(entry.workflow).ifBlank { "Access request" }, style = MaterialTheme.typography.titleMedium)
      HistoryField("Requester", entry.requester)
      HistoryField("Access", entry.access.ifBlank { "Not provided" })
      entry.context?.let { context ->
        HistoryField("Request reason", context.reason.ifBlank { "Not provided" })
        context.notes.forEach { note ->
          val label = if (note.declined) "Decline reason" else "Approval note"
          HistoryField("$label · ${visible(note.actor)}", note.text)
        }
      }
      HistoryField("Status", historyStatus(entry))
      HistoryField("Actor", entry.actor.ifBlank { "Unknown" })
      HistoryField("Event time", epochLabel(entry.at))
      HistoryField("Duration", humanDuration(entry.duration) ?: entry.duration.ifBlank { "Not provided" })
      HistoryField("Access window", historyAccessState(entry, now))
      HistoryField("Access ends", if (entry.expires > 0) epochLabel(entry.expires) else "Unknown / not applicable")
      Text("History is read-only. No approval, decline or revoke actions are available here.",
          style = MaterialTheme.typography.bodySmall)
    }
  }
}

@Composable
private fun HistoryField(label: String, value: String) {
  Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(visible(value), style = MaterialTheme.typography.bodyMedium)
  }
}
