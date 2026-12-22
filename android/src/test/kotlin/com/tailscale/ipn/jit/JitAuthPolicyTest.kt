// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import android.hardware.biometrics.BiometricManager.Authenticators
import android.security.keystore.KeyProperties
import java.security.Signature
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JitAuthPolicyTest {
  private val origin = "https://jit.example.ts.net:8443"

  private fun pair(policy: String): PairCode = Json.decodeFromString(
      """{"origin":"$origin","instance":"instance","login":"user@example.com",
        "secret":"fixture","expires":123$policy}""")

  @Test
  fun pairCodesRequireAnExplicitKnownPolicy() {
    for (field in listOf("", ",\"auth_policy\":null", ",\"auth_policy\":\"SCREEN_LOCK\"",
        ",\"auth_policy\":\"weak\"")) {
      assertTrue(runCatching { pair(field) }.exceptionOrNull() is SerializationException)
    }
  }

  @Test
  fun v3InputBindsPolicyAsFinalField() {
    // Same byte fixture as jitd. No trailing newline.
    for ((wire, expected) in listOf("screen_lock" to JitAuthPolicy.SCREEN_LOCK,
        "biometric" to JitAuthPolicy.BIOMETRIC)) {
      val code = pair(",\"auth_policy\":\"$wire\"")
      assertEquals(expected, code.authPolicy)
      assertEquals("jit-enroll-v3\n$origin\ninstance\nuser@example.com\nfixture\ndecision\ntransport\n$wire",
          code.enrollmentInput("decision", "transport").decodeToString())
    }
  }

  @Test
  fun legacySessionStaysBiometricAndBothPoliciesRoundTrip() {
    val saved = """{"profile":"p","origin":"$origin","auth":{"instance":"i","login":"u",
        "enrollment":"e","token":"","expires":123,"client_cert":""}}"""
    val legacy = restoreSession(saved)
    assertEquals(JitAuthPolicy.BIOMETRIC, legacy.authPolicy)
    for (policy in JitAuthPolicy.entries) {
      val encoded = Session("p", origin, legacy.auth, policy).persisted()
      assertTrue(encoded.contains("\"auth_policy\":\"${policy.wire}\""))
      assertEquals(policy, restoreSession(encoded).authPolicy)
    }
  }

  @Test
  fun onlyScreenLockPolicyPermitsDeviceCredentials() {
    assertEquals(Authenticators.BIOMETRIC_STRONG, JitAuthPolicy.BIOMETRIC.promptMask)
    assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG, JitAuthPolicy.BIOMETRIC.keyMask)
    assertEquals(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL,
        JitAuthPolicy.SCREEN_LOCK.promptMask)
    assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
        JitAuthPolicy.SCREEN_LOCK.keyMask)
  }

  @Test
  fun cancellationAndSubstitutedCryptoObjectsNeverReleaseSigningOperation() {
    val operation = Signature.getInstance("SHA256withECDSA")
    val other = Signature.getInstance("SHA256withECDSA")
    assertTrue(promptResult(operation, null).exceptionOrNull() is PromptCancelled)
    assertTrue(promptResult(operation, other).exceptionOrNull() is KeyUnavailable)
    assertSame(operation, promptResult(operation, operation).getOrThrow())
  }
}
