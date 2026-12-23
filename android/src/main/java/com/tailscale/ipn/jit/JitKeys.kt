// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal class PromptCancelled : Exception()
internal class KeyUnavailable : Exception()
internal class MissingIdentity : Exception()

// Prompt masks and Keystore masks are different Android APIs. Neither allows
// a weak biometric, and a canceled prompt can never release a signing operation.
internal val JitAuthPolicy.promptMask: Int
  get() = BiometricManager.Authenticators.BIOMETRIC_STRONG or
      (if (this == JitAuthPolicy.SCREEN_LOCK) BiometricManager.Authenticators.DEVICE_CREDENTIAL else 0)

internal val JitAuthPolicy.keyMask: Int
  get() = KeyProperties.AUTH_BIOMETRIC_STRONG or
      (if (this == JitAuthPolicy.SCREEN_LOCK) KeyProperties.AUTH_DEVICE_CREDENTIAL else 0)

internal fun promptResult(expected: Signature, returned: Signature?): Result<Signature> = when {
  returned == null -> Result.failure(PromptCancelled())
  returned !== expected -> Result.failure(KeyUnavailable())
  else -> Result.success(expected)
}

internal object JitKeys {
  private const val alias = "jit-mobile-decision-v1"
  fun supported(activity: Activity, policy: JitAuthPolicy): Boolean = Build.VERSION.SDK_INT >= 30 &&
      activity.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true &&
      activity.getSystemService(BiometricManager::class.java)?.canAuthenticate(policy.promptMask) ==
          BiometricManager.BIOMETRIC_SUCCESS

  private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
  private const val transport = "jit-mobile-transport-v2"

  fun clear() {
    val keys = store()
    try {
      keys.deleteEntry(transport)
    } finally {
      keys.deleteEntry(alias)
    }
  }

  // Conscrypt can request raw ECDSA over an already-hashed TLS transcript. Only
  // this background key permits DIGEST_NONE, never the per-use decision key.
  suspend fun generateTransport(): String = withContext(Dispatchers.IO) {
    val spec = KeyGenParameterSpec.Builder(transport, KeyProperties.PURPOSE_SIGN)
        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
        .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
        .setUserAuthenticationRequired(false)
    KeyPairGenerator.getInstance("EC", "AndroidKeyStore").run {
      initialize(spec.build())
      generateKeyPair().public.encoded.encoded()
    }
  }

  suspend fun transportProof(input: ByteArray): String = withContext(Dispatchers.IO) {
    Signature.getInstance("SHA256withECDSA").run {
      initSign(store().getKey(transport, null) as PrivateKey)
      update(input)
      sign().encoded()
    }
  }

  fun transportKey(publicKey: ByteArray): PrivateKey {
    val keys = store()
    if (!keys.containsAlias(alias) || !keys.containsAlias(transport)) throw MissingIdentity()
    require(keys.getCertificate(transport).publicKey.encoded.contentEquals(publicKey))
    return keys.getKey(transport, null) as PrivateKey
  }

  suspend fun generate(policy: JitAuthPolicy): String = withContext(Dispatchers.IO) {
    val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
        .setDigests(KeyProperties.DIGEST_SHA256)
        .setUserAuthenticationRequired(true)
        .setInvalidatedByBiometricEnrollment(policy == JitAuthPolicy.BIOMETRIC)
    if (Build.VERSION.SDK_INT < 30) throw KeyUnavailable()
    spec.setUserAuthenticationParameters(0, policy.keyMask)
    KeyPairGenerator.getInstance("EC", "AndroidKeyStore").run {
      initialize(spec.build())
      generateKeyPair().public.encoded.encoded()
    }
  }

  suspend fun sign(activity: Activity, policy: JitAuthPolicy, title: String, input: ByteArray): String {
    if (Build.VERSION.SDK_INT < 30 || activity !is ComponentActivity || !supported(activity, policy)) {
      throw KeyUnavailable()
    }
    val operation = withContext(Dispatchers.IO) {
      try {
        Signature.getInstance("SHA256withECDSA").apply {
          initSign(store().getKey(alias, null) as PrivateKey)
        }
      } catch (_: Exception) {
        throw KeyUnavailable()
      }
    }
    if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) throw PromptCancelled()
    val authenticated = suspendCancellableCoroutine<Signature> { continuation ->
      fun finish(signature: Signature?) {
        if (continuation.isActive) continuation.resumeWith(promptResult(operation, signature))
      }
      val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
          finish(null)
        }

        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
          finish(result.cryptoObject?.signature)
        }
      }
      val signal = CancellationSignal()
      val builder = BiometricPrompt.Builder(activity).setTitle(title)
          .setAllowedAuthenticators(policy.promptMask)
      // DEVICE_CREDENTIAL owns the negative button in the system prompt.
      if (policy == JitAuthPolicy.BIOMETRIC) {
        builder.setNegativeButton("Cancel", activity.mainExecutor) { _, _ -> finish(null) }
      }
      val prompt = builder.build()
      continuation.invokeOnCancellation { signal.cancel() }
      prompt.authenticate(BiometricPrompt.CryptoObject(operation), signal, activity.mainExecutor, callback)
    }
    return withContext(Dispatchers.IO) {
      authenticated.update(input)
      authenticated.sign().encoded()
    }
  }
}
