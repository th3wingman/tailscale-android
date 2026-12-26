// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

private const val SCREEN_LOCK_POLICY = "screen_lock"
private const val BIOMETRIC_POLICY = "biometric"

@Serializable
enum class JitAuthPolicy(internal val wire: String, val description: String) {
  @SerialName(SCREEN_LOCK_POLICY)
  SCREEN_LOCK(SCREEN_LOCK_POLICY, "a strong biometric or your device PIN, pattern or password"),
  @SerialName(BIOMETRIC_POLICY)
  BIOMETRIC(BIOMETRIC_POLICY, "a strong biometric only (no PIN, pattern or password)"),
}

data class JitState(
    val authPolicy: JitAuthPolicy = JitAuthPolicy.BIOMETRIC,
    val profileId: String? = null,
    val account: String? = null,
    val origin: String? = null,
    val enabled: Boolean = false,
    val notificationsPaused: Boolean = false,
    val connected: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    val pending: List<JitReview> = emptyList(),
    val review: JitReview? = null,
    val pairPreview: String? = null,
    val openId: String? = null,
    val submitting: Boolean = false,
    val expiresAt: Long? = null,
    val renewalStatus: String? = null,
    val history: List<JitHistoryEntry> = emptyList(),
    val historyTruncated: Boolean = false,
    val historyError: String? = null,
    val historyLoading: Boolean = false,
    val refreshing: Boolean = false,
    val syncError: String? = null,
    val lastSyncAt: Long? = null,
    val diagnostics: JitDiagnostics = JitDiagnostics(),
    // Listener restarts on transport rotation even when notifications stay enabled.
    internal val sessionGeneration: Long = 0,
) {
  // A requester may see a pending row solely to withdraw it. That is not
  // an approval task and must not create a badge or a request notification.
  internal val approvalRows: List<JitReview>
    get() = pending.filter { !it.stale && (it.canApprove || it.canDecline) }
  val approvalCount: Int get() = approvalRows.size
}

@Serializable
data class JitHistoryEntry(
    val id: String,
    val workflow: String,
    val requester: String,
    val status: String,
    val actor: String,
    val at: Long,
    val duration: String,
    val expires: Long,
    val access: String,
    val context: JitHistoryContext? = null,
)

@Serializable
data class JitHistoryContext(val reason: String, val notes: List<JitHistoryNote> = emptyList()) {
  override fun toString() = "JitHistoryContext(redacted)"
}

@Serializable
data class JitHistoryNote(val actor: String, val text: String, val declined: Boolean) {
  override fun toString() = "JitHistoryNote(redacted)"
}

data class JitDiagnostics(
    val network: String = "Unknown",
    val vpn: Boolean = false,
    val transport: String = "Unknown",
    val host: String = "Unknown",
    val address: String = "Unknown",
    val port: Int = 0,
    val tls: String = "Unknown",
    val lastEventAt: Long? = null,
    val retries: Int = 0,
    val lastError: String? = null,
    val testing: Boolean = false,
    val testResult: String? = null,
    val logs: List<String> = emptyList(),
)

internal fun JitState.withoutHistory() = copy(
    history = emptyList(), historyTruncated = false, historyError = null, historyLoading = false)

data class JitReview(
    val id: String = "",
    val requester: String = "",
    val originDevice: String = "",
    val instance: String = "",
    val access: String = "",
    val duration: String = "",
    val reason: String = "",
    val expiresAt: String = "",
    val votesHave: Int? = null,
    val votesNeed: Int? = null,
    val status: String = "",
    val canApprove: Boolean = false,
    val canDecline: Boolean = false,
    val stale: Boolean = false,
    val digest: String = "",
    val version: String = "",
    val canCancel: Boolean = false,
)

// Rotation changes transport metadata, never the terms, permissions or security UI.
internal fun JitState.withRenewedSession(s: Session, generation: Long) = copy(
    expiresAt = s.auth.expires, renewalStatus = "Pairing renewed automatically.",
    connected = false, sessionGeneration = generation)

internal fun JitState.renewalFailed(status: Int?) = copy(
    renewalStatus = when (status) {
      409 -> "Server renewal is not due yet. Will retry automatically."
      404 -> "Server renewal unavailable. Will retry before pairing expires."
      else -> "Pairing renewal failed. Will retry while the pairing is valid."
    })

internal const val REQUEST_CHANGED = "This request changed or is no longer in your inbox."

// A detail has a signing digest; the equivalent inbox row does not. Compare
// the server version and all displayed terms, including current permissions.
private fun JitReview.matchesRow(row: JitReview) =
    copy(digest = "", stale = false) == row.copy(stale = false)

internal fun JitState.withoutReview(reason: String?) = copy(
    openId = null, review = null, busy = submitting, message = if (submitting) null else reason)

internal fun JitState.recorded(result: Outcome) = copy(
    review = null, openId = null,
    message = if (result.status == "cancelled") "Request cancelled."
        else "Decision recorded: ${result.status} (${result.count}/${result.required})")

internal fun JitState.withInbox(inbox: Pending): JitState {
  val next = copy(pending = inbox.requests, notificationsPaused = inbox.paused)
  val id = openId ?: review?.id ?: return next
  // During a detail fetch, the previous inbox row is the version the user tapped.
  val expected = review ?: pending.firstOrNull { it.id == id }
  val current = inbox.requests.firstOrNull { it.id == id }
  if (current == null || expected?.matchesRow(current) == false) {
    return next.withoutReview(REQUEST_CHANGED)
  }
  return next
}

// A failed list is not evidence that a request disappeared. Keep the detail
// visible but require an explicit refresh; don't interrupt a decision in flight.
internal fun JitState.syncFailed(reason: String) = copy(
    pending = pending.map { it.copy(stale = true) },
    review = if (busy) review else review?.copy(stale = true),
    syncError = reason,
    message = if (message == null || message == syncError) reason else message)

internal fun JitState.inboxSynchronized(inbox: Pending, at: Long): JitState {
  val next = withInbox(inbox)
  return next.copy(lastSyncAt = at, syncError = null,
      message = next.message.takeUnless { syncError != null && it == syncError })
}

internal fun JitState.listenerUnavailable(): JitState =
    if (enabled) syncFailed(STREAM_UNAVAILABLE) else this

internal fun JitState.withoutListenerError(): JitState =
    if (syncError == STREAM_UNAVAILABLE) copy(syncError = null,
        message = message.takeUnless { it == STREAM_UNAVAILABLE }) else this

internal fun JitState.withDetail(detail: JitReview): JitState {
  if (openId != detail.id || review != null) return this
  // Cold notification opens can start before the first inbox snapshot arrives.
  val row = pending.firstOrNull { it.id == detail.id }
  if (row != null && !detail.matchesRow(row)) return withoutReview(REQUEST_CHANGED)
  return copy(review = detail, busy = false)
}
