// Shared helpers for the JIT approvals UI: VPN/profile status, time formatting, safe dashboard link.
package com.tailscale.ipn.ui.view.jit

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.tailscale.ipn.jit.JitState
import com.tailscale.ipn.ui.dataSource.UserSwitcherDataSourceImpl
import com.tailscale.ipn.ui.model.Ipn
import com.tailscale.ipn.ui.model.IpnLocal
import com.tailscale.ipn.ui.notifier.Notifier
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Read-only view of the Tailscale profiles and the VPN. Never switches profile or toggles VPN. */
internal class VpnInfo(
    val profiles: List<IpnLocal.LoginProfile>,
    val currentId: String?,
    val running: Boolean,
) {
  fun label(id: String?): String? =
      profiles.firstOrNull { it.ID == id }?.let { p ->
        p.NetworkProfile?.tailnetNameForDisplay()?.takeIf { it.isNotBlank() } ?: p.Name
      }

  /** True only when the VPN is on and its active profile is [id]. */
  fun onFor(id: String?): Boolean = running && id != null && id == currentId
}

@Composable
internal fun rememberVpnInfo(): VpnInfo {
  val state by Notifier.state.collectAsState()
  val scope = rememberCoroutineScope()
  var profiles by remember { mutableStateOf<List<IpnLocal.LoginProfile>>(emptyList()) }
  var current by remember { mutableStateOf<String?>(null) }
  // Reload when the VPN state changes: the active profile may have changed.
  LaunchedEffect(state) {
    UserSwitcherDataSourceImpl()
        .loadProfiles(
            scope,
            onProfiles = { r -> r.onSuccess { profiles = it.filter { p -> !p.isEmpty() } } },
            onCurrentProfile = { r -> r.onSuccess { current = it.ID } },
        )
  }
  return VpnInfo(profiles, current, state == Ipn.State.Running)
}

/** Short, human status. Notification state is separate from the VPN. */
internal fun statusText(s: JitState): String =
    when {
      s.profileId == null -> "Not paired"
      !s.enabled -> "Alerts off"
      s.notificationsPaused -> "Alerts paused on dashboard"
      s.connected -> "Listening for requests"
      else -> "Offline, reconnecting"
    }

internal fun parseInstant(s: String): Instant? =
    runCatching { OffsetDateTime.parse(s).toInstant() }.getOrNull()
        ?: runCatching { Instant.parse(s) }.getOrNull()

/** "Today 3:45 PM (in 12 min)" in the device zone; falls back to the exact server text. */
internal fun localDeadline(raw: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
  val t = parseInstant(raw) ?: return raw
  val abs = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(zone).format(t)
  return "$abs (${relative(Duration.between(now, t))})"
}

internal fun relative(d: Duration): String {
  val past = d.isNegative
  val m = d.abs().toMinutes()
  val body = when {
    m < 1 -> "under a minute"
    m < 60 -> "$m min"
    m < 48 * 60 -> "${m / 60} h ${m % 60} min"
    else -> "${m / (24 * 60)} days"
  }
  return if (past) "$body ago" else "in $body"
}

// ---- Request rendering (pure, unit-tested). Server strings are untrusted: nothing is dropped or
// reinterpreted; parsing only splits for layout, and every original string stays reachable via
// the technical-details section. `visible` makes invisible/control characters explicit.

/** Display-only: control and format characters (e.g. bidi overrides) become literal \uXXXX. */
internal fun visible(s: String, newline: Boolean = true): String {
  val b = StringBuilder()
  var i = 0
  while (i < s.length) {
    val cp = s.codePointAt(i)
    val n = Character.charCount(cp)
    val t = Character.getType(cp)
    if (!newline && cp == '\n'.code) {
      b.append("⏎ ")
    } else if ((Character.isISOControl(cp) && cp != '\n'.code) || t == Character.FORMAT.toInt() ||
        t == Character.UNASSIGNED.toInt() || t == Character.SURROGATE.toInt()) {
      b.append("\\u").append("%04X".format(cp))
    } else b.appendCodePoint(cp)
    i += n
  }
  return b.toString()
}

internal enum class GrantKind { Flow, Target, Attribute, Resource, Okta, Google, Other }

/** One line of the server's `access` text. [parts] are plain quoted tokens when the value is made
 *  only of simple quoted tokens, otherwise the whole value verbatim. [raw] is always the exact line. */
internal data class GrantLine(val kind: GrantKind, val parts: List<String>, val raw: String)

internal data class AccessView(val flow: String?, val lines: List<GrantLine>) {
  /** Everything except the one Flow line used as the header (first), in server order. Extra Flow lines stay. */
  val grants: List<GrantLine>
    get() {
      val header = lines.indexOfFirst { it.kind == GrantKind.Flow }
      return lines.filterIndexed { i, _ -> i != header }
    }
}

private val GRANT_LINE = Regex("^(Flow|Target|Attribute|Resource|Okta|Google): (.*)$")
private val QUOTED = Regex("\"([^\"\\\\]*)\"")

internal fun parseAccess(access: String): AccessView {
  val lines =
      access.split("\n").filter { it.isNotEmpty() }.map { raw ->
        val m = GRANT_LINE.matchEntire(raw)
        if (m == null) return@map GrantLine(GrantKind.Other, listOf(raw), raw)
        val value = m.groupValues[2]
        val tokens = QUOTED.findAll(value).toList()
        val rest = QUOTED.replace(value, "")
        val simple = tokens.isNotEmpty() && rest.all { it == ' ' || it == '(' || it == ')' }
        GrantLine(
            GrantKind.valueOf(m.groupValues[1]),
            if (simple) tokens.map { it.groupValues[1] } else listOf(value),
            raw)
      }
  val flow = lines.firstOrNull { it.kind == GrantKind.Flow }?.parts?.firstOrNull()
  return AccessView(flow, lines)
}

/** First [max] non-flow grant lines and how many remain, for compact cards. */
internal fun summaryGrants(a: AccessView, max: Int): Pair<List<GrantLine>, Int> {
  val g = a.grants
  return g.take(max) to (g.size - max).coerceAtLeast(0)
}

internal fun grantLabel(k: GrantKind): String =
    when (k) {
      GrantKind.Flow -> "Flow"
      GrantKind.Target -> "Target device"
      GrantKind.Attribute -> "Attribute"
      GrantKind.Resource -> "Resource"
      GrantKind.Okta -> "Okta group"
      GrantKind.Google -> "Google group"
      GrantKind.Other -> "Other"
    }

internal fun grantText(g: GrantLine): String {
  val first = g.parts.first()
  val rest = g.parts.drop(1)
  val text =
      when {
        rest.isEmpty() -> first
        g.kind == GrantKind.Okta || g.kind == GrantKind.Google -> first + " (" + rest.joinToString(", ") + ")"
        g.kind == GrantKind.Resource -> first + " — " + rest.joinToString(" — ")
        else -> g.parts.joinToString(" / ")
      }
  return visible(text)
}

/** Origin device as sent: `"name" ("id")`. [name]/[id] are null when the text has another shape. */
internal data class DeviceView(val name: String?, val id: String?, val raw: String)

private val DEVICE = Regex("^\"([^\"\\\\]*)\" \\(\"([^\"\\\\]*)\"\\)$")

internal fun parseDevice(raw: String): DeviceView {
  val m = DEVICE.matchEntire(raw) ?: return DeviceView(null, null, raw)
  return DeviceView(m.groupValues[1].ifBlank { null }, m.groupValues[2].ifBlank { null }, raw)
}

/** Granted length and optional fixed window, parsed from the server's free-form timing text. */
internal data class TimingView(
    val human: String?,
    val granted: String?,
    val requested: String?,
    val start: String?,
    val end: String?,
    val raw: String,
)

private val TIMING_NOW = Regex("^(\\S+) from approval(?: \\(requested (\\S+)\\))?$")
private val TIMING_WINDOW = Regex("^(\\S+) from (\\S+) until (\\S+) \\(requested (\\S+)\\)$")

internal fun parseTiming(raw: String): TimingView {
  TIMING_NOW.matchEntire(raw)?.let {
    val g = it.groupValues[1]
    val req = it.groupValues[2].ifEmpty { null }
    return TimingView(humanDuration(g), g, req, null, null, raw)
  }
  TIMING_WINDOW.matchEntire(raw)?.let {
    val g = it.groupValues[1]
    return TimingView(humanDuration(g), g, it.groupValues[4], it.groupValues[2], it.groupValues[3], raw)
  }
  return TimingView(humanDuration(raw), null, null, null, null, raw)
}

private val GO_DURATION = Regex("^(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+(?:\\.\\d+)?)s)?$")

/** "1h30m0s" -> "1 hour 30 minutes". Null when [s] is not a plain Go duration. */
internal fun humanDuration(s: String): String? {
  if (s.isEmpty()) return null
  val m = GO_DURATION.matchEntire(s) ?: return null
  val h = m.groupValues[1].toLongOrNull() ?: 0
  val min = m.groupValues[2].toLongOrNull() ?: 0
  val sec = m.groupValues[3]
  val parts = mutableListOf<String>()
  if (h > 0) parts += "$h ${if (h == 1L) "hour" else "hours"}"
  if (min > 0) parts += "$min ${if (min == 1L) "minute" else "minutes"}"
  if (sec.isNotEmpty() && sec.toDouble() > 0) parts += "$sec ${if (sec == "1") "second" else "seconds"}"
  if (parts.isEmpty()) return "0 seconds"
  val days = if (h >= 48 && h % 24 == 0L) " (${h / 24} days)" else ""
  return parts.joinToString(" ") + days
}

/** Device-zone absolute time; falls back to the exact server text when unparsable. */
internal fun localTime(raw: String, zone: ZoneId = ZoneId.systemDefault()): String {
  val t = parseInstant(raw) ?: return raw
  return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(zone).format(t)
}

internal const val SAME_ACCOUNT_NOTE =
    "JIT treats this request as coming from the same account as yours, so it can't be declined here. " +
        "To cancel it, connect the VPN and use My requests."

// ---- Compact phone layout helpers (pure).

/** "today 3:45 PM (in 12 min)", "tomorrow ...", else a medium date; exact server text if unparsable. */
internal fun deadlineShort(
    raw: String,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
): String {
  val t = parseInstant(raw) ?: return raw
  val today = now.atZone(zone).toLocalDate()
  val day = t.atZone(zone).toLocalDate()
  val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(zone).format(t)
  val whenText =
      when (day) {
        today -> "today $time"
        today.plusDays(1) -> "tomorrow $time"
        today.minusDays(1) -> "yesterday $time"
        else -> DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(zone).format(t)
      }
  return "$whenText (${relative(Duration.between(now, t))})"
}

/** The single wrapping status line under the title: votes, exact status, paired profile. */
internal fun reviewMeta(votesHave: Int?, votesNeed: Int?, status: String, profile: String?): List<String> =
    listOfNotNull(
        if (votesHave != null && votesNeed != null) "$votesHave/$votesNeed approvals" else null,
        visible(status).takeIf { it.isNotBlank() },
        profile?.takeIf { it.isNotBlank() }?.let { visible(it) },
    )

/** "Requested by X from Y": whole device name, falling back to the exact device text. */
internal fun whoLine(requester: String, device: DeviceView): String =
    "Requested by " + visible(requester) + " from " + visible(device.name ?: device.raw.ifBlank { "unknown device" })

/** "Access for 1 hour. Decide by today 3:45 PM (in 12 min)." Exact text stays in technical details. */
internal fun timeLine(timing: TimingView, rawDuration: String, expiresAt: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String =
    "Access for " + (timing.human ?: visible(rawDuration).ifBlank { "unknown length" }) +
        ". Decide by " + deadlineShort(expiresAt, now, zone) + "."

/** Quoted reason with visible line-break markers; no truncation. */
internal fun reasonText(reason: String): String =
    if (reason.isBlank()) "No reason given" else "“" + visible(reason, newline = false) + "”"

/** Own-request label. Cancel-only rows say the request is the user's and waits for others. */
internal fun ownRequestLabel(canCancel: Boolean, canApprove: Boolean): String? =
    when {
      !canCancel -> null
      canApprove -> "Your request"
      else -> "Your request (awaiting approval)"
    }
