// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import java.security.MessageDigest
import kotlinx.serialization.Serializable

internal const val RENEWAL_LIFETIME = 7_776_000L
internal const val RENEWAL_WINDOW = 2_592_000L
// Match the server certificate's three-minute NotBefore allowance.
internal const val RENEWAL_CLOCK_SKEW = 180L
internal const val RENEWAL_REMINDER_WINDOW = 604_800L

internal fun renewalDelay(expires: Long, at: Long = now()): Long =
    (expires - at - RENEWAL_WINDOW).coerceAtLeast(0)

internal fun renewalDue(expires: Long, at: Long = now()) =
    expires > at && renewalDelay(expires, at) == 0L

internal fun validateEnrollmentExpiry(expires: Long, at: Long = now()) {
  // A legacy server may ignore the capability header and still issue 24 hours.
  require(expires > at && expires <= at + RENEWAL_LIFETIME + RENEWAL_CLOCK_SKEW)
}

@Serializable
internal class Renewal(val expires: Long, val client_cert: String)

internal enum class RenewalResult { COMPLETE, RETRY }

internal enum class ProfileRestoreAction { IGNORE, RESET, ACTIVATE }

internal fun profileRestoreAction(
    matching: Result<Boolean>, expectedGeneration: Long, currentGeneration: Long,
): ProfileRestoreAction {
  if (currentGeneration != expectedGeneration) return ProfileRestoreAction.IGNORE
  // Exceptions/timeouts propagate to the existing non-destructive retry path.
  return if (matching.getOrThrow()) ProfileRestoreAction.ACTIVATE else ProfileRestoreAction.RESET
}

internal enum class RenewalNotice { NONE, FIRST, REMINDER }

internal fun renewalNoticePhase(saved: String?, certificateId: String): RenewalNotice =
    RenewalNotice.entries.firstOrNull { saved == "$certificateId:${it.name}" } ?: RenewalNotice.NONE

internal fun nextRenewalNotice(
    expires: Long?, previous: RenewalNotice, status: Int?, at: Long = now(),
): RenewalNotice = when {
  status == 409 || previous == RenewalNotice.REMINDER -> RenewalNotice.NONE
  expires == null -> if (previous == RenewalNotice.NONE) RenewalNotice.FIRST else RenewalNotice.NONE
  expires <= at -> RenewalNotice.NONE
  expires - at <= RENEWAL_REMINDER_WINDOW -> RenewalNotice.REMINDER
  previous == RenewalNotice.NONE -> RenewalNotice.FIRST
  else -> RenewalNotice.NONE
}

internal val Session.renewalId: String
  get() = MessageDigest.getInstance("SHA-256").digest(auth.client_cert.toByteArray()).encoded()

internal fun renewedSession(s: Session, result: Renewal, at: Long = now()): Session {
  require(s.auth.expires > at && result.expires > s.auth.expires)
  validateEnrollmentExpiry(result.expires, at)
  val old = clientCertificate(s.auth.client_cert, s.auth.expires, at)
  val replacement = clientCertificate(result.client_cert, result.expires, at)
  require(replacement.publicKey.encoded.contentEquals(old.publicKey.encoded))
  return Session(s.profile, s.origin,
      Enrollment(s.auth.instance, s.auth.login, s.auth.enrollment, s.auth.token,
          result.expires, result.client_cert), s.authPolicy)
}

// SharedPreferences.commit updates its in-memory map even when disk I/O fails.
// Restore that map on failure as well. The caller serializes this short, synchronous
// compare-and-commit with local deletion on Main: no suspended write can resurrect it.
internal fun commitMatchingSession(
    expected: String, replacement: String, read: () -> String?, write: (String) -> Boolean,
): Boolean {
  if (read() != expected) return false
  return try {
    if (write(replacement)) true else {
      runCatching { write(expected) }
      false
    }
  } catch (_: Exception) {
    runCatching { write(expected) }
    false
  }
}
