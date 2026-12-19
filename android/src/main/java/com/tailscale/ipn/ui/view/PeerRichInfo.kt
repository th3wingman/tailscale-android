// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.ui.view

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.tailscale.ipn.App
import com.tailscale.ipn.R
import com.tailscale.ipn.ui.localapi.Client
import com.tailscale.ipn.ui.localapi.awaitPing
import com.tailscale.ipn.ui.localapi.awaitStatus
import com.tailscale.ipn.ui.model.GoZeroTimeString
import com.tailscale.ipn.ui.model.IpnState
import com.tailscale.ipn.ui.model.Tailcfg
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.delay

private enum class PeerPresence(val titleRes: Int) {
  Active(R.string.active),
  Online(R.string.online),
  Offline(R.string.offline),
}

internal enum class PeerPath(val titleRes: Int) {
  Direct(R.string.direct_connection),
  Relay(R.string.peer_relayed_connection),
}

private const val PeerTestSampleCount = 10
private const val PeerTestIntervalMs = 1_000L

@Composable
internal fun PeerRichInfo(
    peer: Tailcfg.Node,
    isTv: Boolean,
    modifier: Modifier = Modifier,
) {
  val client = remember { Client(App.get().applicationScope) }
  var peerStatus by remember(peer.StableID) { mutableStateOf<IpnState.PeerStatus?>(null) }
  var statusUnavailable by remember(peer.StableID) { mutableStateOf(false) }
  var refreshGeneration by remember(peer.StableID) { mutableIntStateOf(0) }
  var isRefreshing by remember(peer.StableID) { mutableStateOf(false) }
  var testGeneration by remember(peer.StableID) { mutableIntStateOf(0) }
  var isTesting by remember(peer.StableID) { mutableStateOf(false) }
  var testSamples by remember(peer.StableID) { mutableStateOf(emptyList<Double?>()) }

  LaunchedEffect(peer.StableID, refreshGeneration) {
    isRefreshing = true
    peerStatus = null
    statusUnavailable = false

    client
        .awaitStatus()
        .onSuccess { status ->
          peerStatus = findPeerStatusForNode(status, peer)
          statusUnavailable = peerStatus == null
        }
        .onFailure { statusUnavailable = true }

    isRefreshing = false
  }

  LaunchedEffect(peer.StableID, testGeneration) {
    if (testGeneration == 0) return@LaunchedEffect

    isTesting = true
    testSamples = emptyList()
    try {
      repeat(PeerTestSampleCount) { attemptIndex ->
        val startNanos = System.nanoTime()
        val sample = pingSampleLatencyMs(client.awaitPing(peer))
        testSamples = testSamples + sample

        if (attemptIndex < PeerTestSampleCount - 1) {
          val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000
          delay((PeerTestIntervalMs - elapsedMs).coerceAtLeast(0L))
        }
      }
    } finally {
      isTesting = false
    }
  }

  val location = peerLocation(peer, peerStatus)
  val presence = peerPresence(peer, peerStatus)
  val path = peerPath(peerStatus)
  val ipv4 = peer.primaryIPv4Address
  val ipv6 = peer.primaryIPv6Address
  val os = peer.Hostinfo.OS?.takeIf { it.isNotBlank() }
  val rx = formatCompactPeerBytes(peerStatus?.RxBytes)
  val tx = formatCompactPeerBytes(peerStatus?.TxBytes)
  val pingSummary = summarizePeerPingSamples(testSamples)
  val failedTestCount = testSamples.count { it == null }
  val hasTested = testGeneration > 0
  val lastHandshake = formatPeerRelativeTimeLabel(peerStatus?.LastHandshake)
  val lastWrite = formatPeerRelativeTimeLabel(peerStatus?.LastWrite)
  val unavailable = stringResource(R.string.unavailable)
  val rxValue = if (statusUnavailable) unavailable else rx ?: unavailable
  val txValue = if (statusUnavailable) unavailable else tx ?: unavailable
  val latencyValue =
      when {
        pingSummary != null ->
            stringResource(
                R.string.peer_test_summary,
                formatLatencyMs(pingSummary.minMs).orEmpty(),
                formatLatencyMs(pingSummary.meanMs).orEmpty(),
                formatLatencyMs(pingSummary.maxMs).orEmpty(),
            )
        isTesting -> stringResource(R.string.peer_test_no_replies_yet)
        hasTested -> stringResource(R.string.peer_test_no_replies)
        else -> stringResource(R.string.test_to_measure)
      }
  val latencySupportingText =
      when {
        pingSummary != null -> {
          val parts = mutableListOf<String>()
          if (isTesting) {
            parts +=
                stringResource(
                    R.string.peer_test_progress,
                    testSamples.size,
                    PeerTestSampleCount,
                )
          } else {
            parts += stringResource(R.string.peer_test_sample_count, testSamples.size)
          }
          parts += stringResource(R.string.peer_test_min_mean_max)
          parts +=
              stringResource(
                  R.string.peer_test_variation,
                  formatLatencyMs(pingSummary.variationMs) ?: unavailable,
              )
          parts += stringResource(R.string.peer_test_failed_count, pingSummary.failedCount)
          parts.joinToString(separator = " · ")
        }
        isTesting -> {
          val parts =
              mutableListOf(
                  stringResource(
                      R.string.peer_test_progress,
                      testSamples.size,
                      PeerTestSampleCount,
                  ),
                  stringResource(R.string.peer_test_failed_count, failedTestCount),
              )
          parts.joinToString(separator = " · ")
        }
        hasTested -> {
          val parts =
              mutableListOf(
                  stringResource(R.string.peer_test_sample_count, testSamples.size),
                  stringResource(R.string.peer_test_failed_count, failedTestCount),
                  stringResource(R.string.peer_test_retry),
              )
          parts.joinToString(separator = " · ")
        }
        else -> null
      }

  Surface(
      modifier = modifier.fillMaxWidth(),
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      shape = MaterialTheme.shapes.large,
  ) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          PeerInfoChip(stringResource(presence.titleRes))
          path?.let { PeerInfoChip(stringResource(it.titleRes)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
          TextButton(onClick = { testGeneration++ }, enabled = !isTesting) {
            Text(
                text = stringResource(if (isTesting) R.string.peer_test_testing else R.string.test)
            )
          }
          IconButton(onClick = { refreshGeneration++ }, enabled = !isRefreshing) {
            if (isRefreshing) {
              CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
              Icon(
                  painter = painterResource(R.drawable.redo_24px),
                  contentDescription = stringResource(R.string.refresh_peer_info),
              )
            }
          }
        }
      }

      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ipv4?.let {
          PeerInfoValueRow(
              title = stringResource(R.string.ipv4),
              value = it,
              copyValue = it,
              isTv = isTv,
          )
        }
        ipv6?.let {
          PeerInfoValueRow(
              title = stringResource(R.string.ipv6),
              value = it,
              copyValue = it,
              isTv = isTv,
          )
        }
        location?.let { PeerInfoValueRow(title = stringResource(R.string.location), value = it) }
        os?.let { PeerInfoValueRow(title = stringResource(R.string.os), value = it) }
      }

      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          PeerMetric(
              modifier = Modifier.weight(1f),
              title = stringResource(R.string.received),
              value = rxValue,
          )
          PeerMetric(
              modifier = Modifier.weight(1f),
              title = stringResource(R.string.sent),
              value = txValue,
          )
        }
        PeerMetric(
            modifier = Modifier.fillMaxWidth(),
            title = stringResource(R.string.latency),
            value = latencyValue,
            supportingText = latencySupportingText,
        )
      }

      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        lastHandshake?.let {
          PeerInfoValueRow(title = stringResource(R.string.last_handshake), value = it)
        }
        lastWrite?.let {
          PeerInfoValueRow(title = stringResource(R.string.last_packet_sent), value = it)
        }
      }

      if (statusUnavailable) {
        Text(
            text = stringResource(R.string.unavailable_refresh_to_retry),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun PeerMetric(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
) {
  Surface(
      modifier = modifier,
      color = MaterialTheme.colorScheme.surfaceContainerHighest,
      shape = MaterialTheme.shapes.medium,
  ) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(
          text = title,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(text = value, style = MaterialTheme.typography.bodyMedium)
      supportingText?.let {
        Text(
            text = it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun PeerInfoChip(text: String) {
  Box(
      modifier =
          Modifier.background(
                  color = MaterialTheme.colorScheme.surfaceContainerHighest,
                  shape = RoundedCornerShape(percent = 50),
              )
              .padding(horizontal = 10.dp, vertical = 6.dp)
  ) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
  }
}

@Composable
private fun PeerInfoValueRow(
    title: String,
    value: String,
    copyValue: String? = null,
    isTv: Boolean = false,
) {
  val clipboardManager = LocalClipboardManager.current
  val copyable = !isTv && !copyValue.isNullOrBlank()
  val modifier =
      if (copyable) {
        Modifier.clickable { clipboardManager.setText(AnnotatedString(copyValue.orEmpty())) }
      } else {
        Modifier
      }

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
          text = title,
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (copyable) {
        Spacer(modifier = Modifier.weight(1f))
        Icon(
            painter = painterResource(R.drawable.clipboard),
            contentDescription = stringResource(R.string.copy_to_clipboard),
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    Text(text = value, style = MaterialTheme.typography.bodyLarge)
    HorizontalDivider()
  }
}

internal fun findPeerStatusForNode(
    status: IpnState.Status,
    peer: Tailcfg.Node,
): IpnState.PeerStatus? {
  val peersByKey = status.Peer.orEmpty()
  val peers = peersByKey.values
  return peers.firstOrNull { it.ID.isNotEmpty() && it.ID == peer.StableID }
      ?: peersByKey[peer.Key]
      ?: peers.firstOrNull { it.PublicKey.isNotEmpty() && it.PublicKey == peer.Key }
      ?: peers.firstOrNull { it.NodeID != 0L && it.NodeID == peer.ID }
}

private fun peerLocation(peer: Tailcfg.Node, status: IpnState.PeerStatus?): String? {
  val location = status?.Location ?: peer.Hostinfo.Location
  val city = location?.City?.takeIf { it.isNotBlank() }
  val country = location?.Country?.takeIf { it.isNotBlank() }
  return listOfNotNull(city, country).distinct().joinToString(", ").ifBlank { null }
}

private fun peerPresence(peer: Tailcfg.Node, status: IpnState.PeerStatus?): PeerPresence =
    when {
      status?.Active == true -> PeerPresence.Active
      status?.Online == true || (status == null && peer.Online == true) -> PeerPresence.Online
      else -> PeerPresence.Offline
    }

internal fun peerPath(status: IpnState.PeerStatus?): PeerPath? =
    when {
      !status?.CurAddr.isNullOrBlank() -> PeerPath.Direct
      !status?.PeerRelay.isNullOrBlank() -> PeerPath.Relay
      else -> null
    }

private fun formatLatencyMs(latencyMs: Double?): String? =
    latencyMs?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1f ms", it) }

internal fun pingSampleLatencyMs(result: Result<IpnState.PingResult>): Double? {
  val pingResult = result.getOrNull() ?: return null
  if (pingResult.Err.isNotEmpty()) return null
  return (pingResult.LatencySeconds * 1000).takeIf { it > 0 }
}

internal data class PeerPingSummary(
    val minMs: Double,
    val meanMs: Double,
    val maxMs: Double,
    val variationMs: Double?,
    val failedCount: Int,
)

internal fun summarizePeerPingSamples(samples: List<Double?>): PeerPingSummary? {
  val successfulSamples = samples.filterNotNull()
  if (successfulSamples.isEmpty()) return null

  val variationMs =
      successfulSamples
          .zipWithNext { previous, next -> kotlin.math.abs(next - previous) }
          .takeIf { it.isNotEmpty() }
          ?.average()

  return PeerPingSummary(
      minMs = successfulSamples.minOrNull() ?: return null,
      meanMs = successfulSamples.average(),
      maxMs = successfulSamples.maxOrNull() ?: return null,
      variationMs = variationMs,
      failedCount = samples.size - successfulSamples.size,
  )
}

internal fun formatCompactPeerBytes(bytes: Long?): String? {
  if (bytes == null || bytes < 0) return null

  val units = arrayOf("B", "KB", "MB", "GB", "TB", "PB")
  var value = bytes.toDouble()
  var unitIndex = 0
  while (value >= 1000 && unitIndex < units.lastIndex) {
    value /= 1000
    unitIndex++
  }

  if (unitIndex == 0) {
    return String.format(Locale.US, "%.0f %s", value, units[unitIndex])
  }

  val formatted = String.format(Locale.US, "%.1f", value).removeSuffix(".0")
  return "$formatted ${units[unitIndex]}"
}

@Composable
internal fun formatPeerRelativeTimeLabel(goTime: String?): String? {
  val timestamp = parseGoTimestampMillis(goTime) ?: return null
  return DateUtils.getRelativeTimeSpanString(
          timestamp,
          System.currentTimeMillis(),
          DateUtils.MINUTE_IN_MILLIS,
          DateUtils.FORMAT_ABBREV_RELATIVE,
      )
      .toString()
}

internal fun parseGoTimestampMillis(goTime: String?): Long? {
  if (goTime.isNullOrBlank() || goTime == GoZeroTimeString) return null
  return try {
    Instant.parse(goTime).toEpochMilli()
  } catch (_: DateTimeParseException) {
    null
  }
}
