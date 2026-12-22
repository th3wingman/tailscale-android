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
) {
  // A requester may see a pending row solely to withdraw it. That is not
  // an approval task and must not create a badge or a request notification.
  internal val approvalRows: List<JitReview>
    get() = pending.filter { !it.stale && (it.canApprove || it.canDecline) }
  val approvalCount: Int get() = approvalRows.size
}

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
    message = message ?: reason)

internal fun JitState.withDetail(detail: JitReview): JitState {
  if (openId != detail.id || review != null) return this
  // Cold notification opens can start before the first inbox snapshot arrives.
  val row = pending.firstOrNull { it.id == detail.id }
  if (row != null && !detail.matchesRow(row)) return withoutReview(REQUEST_CHANGED)
  return copy(review = detail, busy = false)
}
