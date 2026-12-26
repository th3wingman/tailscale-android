// Pure display policy for the read-only mobile history and inbox filters.
package com.tailscale.ipn.ui.view.jit

import com.tailscale.ipn.jit.JitHistoryEntry
import com.tailscale.ipn.jit.JitReview
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal enum class PendingFilter(val label: String) {
  All("All"), Review("To review"), Own("My requests")
}

internal enum class HistoryFilter(val label: String, val status: String?) {
  All("All", null), Approved("Approved", "approved"), Scheduled("Scheduled", "scheduled"),
  Declined("Declined", "declined"), Expired("Expired", "expired"), Revoked("Revoked", "revoked"),
  Cancelled("Cancelled", "cancelled")
}

internal fun pendingMatches(row: JitReview, query: String, filter: PendingFilter): Boolean {
  val eligible = when (filter) {
    PendingFilter.All -> true
    PendingFilter.Review -> row.canApprove || row.canDecline
    PendingFilter.Own -> row.canCancel
  }
  val needle = query.trim()
  return eligible && (needle.isEmpty() || listOf(row.requester, row.access, row.originDevice,
      row.reason, row.status).any { visible(it).contains(needle, ignoreCase = true) })
}

/** Defense in depth: a rolling 24-hour window, with the transport's 180s clock-skew allowance. */
internal fun historyInWindow(row: JitHistoryEntry, now: Long): Boolean =
    row.at > 0 && row.at <= now + 180 && row.at > now - 86_400 &&
        HistoryFilter.entries.any { it.status == row.status }

internal fun historyRows(
    rows: List<JitHistoryEntry>, query: String, filter: HistoryFilter, now: Long,
): List<JitHistoryEntry> {
  val needle = query.trim()
  return rows.asSequence().filter { historyInWindow(it, now) }
      .filter { filter.status == null || it.status == filter.status }
      .filter { row -> needle.isEmpty() || listOf(row.workflow, row.requester, row.actor,
          row.access, row.status, row.duration, row.context?.reason.orEmpty())
          .any { visible(it).contains(needle, ignoreCase = true) } ||
          row.context?.notes.orEmpty().any { note ->
            visible(note.actor).contains(needle, ignoreCase = true) ||
                visible(note.text).contains(needle, ignoreCase = true)
          } }
      .sortedByDescending { it.at }.distinctBy { it.id }.toList()
}

internal fun historyStatus(row: JitHistoryEntry): String =
    HistoryFilter.entries.firstOrNull { it.status == row.status }?.label ?: "Unavailable"

internal fun historyAccessState(row: JitHistoryEntry, now: Long): String = when {
  row.status != "approved" && row.status != "scheduled" -> historyStatus(row)
  row.expires <= 0 -> "Access end time unavailable"
  row.expires <= now -> "Access window ended"
  row.status == "scheduled" -> "Scheduled · ends ${epochLabel(row.expires)}"
  else -> "Approved · ends ${epochLabel(row.expires)}"
}

internal fun epochLabel(seconds: Long?, zone: ZoneId = ZoneId.systemDefault()): String {
  if (seconds == null || seconds <= 0) return "Unknown"
  return runCatching {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(zone).format(Instant.ofEpochSecond(seconds))
  }.getOrDefault("Unknown")
}

internal fun renewalLabel(expires: Long?, now: Long): String = when {
  expires == null || expires <= 0 -> "Pairing expiry unknown"
  expires <= now -> "Pairing expired"
  now >= expires - 2_592_000 -> "Automatic renewal window is open"
  else -> "Automatic renewal from ${epochLabel(expires - 2_592_000)}"
}

internal fun pendingExpired(row: JitReview, now: Long): Boolean =
    parseInstant(row.expiresAt)?.epochSecond?.let { it <= now } ?: true
