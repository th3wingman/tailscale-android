// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class JitDeclineNoteTest {
  @Test
  fun embeddedUnicodeSeparatorsAndControlsAreNotSingleLine() {
    for (separator in listOf('\u2028', '\u2029', '\n', '\r', '\t', '\u0085')) {
      assertEquals("Single line, no control characters", declineNoteError("first${separator}second"))
    }
  }

  @Test
  fun declineReasonMustBeNonblankAndUnpadded() {
    for (reason in listOf("", "  ", " leading", "trailing ", "\u2028", "end\u2029")) {
      assertNotNull(declineNoteError(reason))
    }
    assertNull(declineNoteError("Not needed — already resolved"))
  }

  @Test
  fun lengthLimitCountsUtf8Bytes() {
    val limit = "é".repeat(250)
    assertNull(declineNoteError(limit))
    assertNotNull(declineNoteError(limit + "x"))
  }
}
