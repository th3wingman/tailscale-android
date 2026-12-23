// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import java.net.InetAddress
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JitTransportTest {
  @Test
  fun enrollmentUsesOnlyThePairedPrivateHost() {
    val host = "https://jit-node.example.ts.net"
    assertEquals(host, privateOrigin("$host:8443"))
    for (invalid in listOf(host, "$host:443", "$host:8443/", "$host:8443?x", "$host:8443#x",
        "$host.other:8443", "http://jit.example.ts.net:8443", "https://user@jit.example.ts.net:8443")) {
      assertTrue(runCatching { privateOrigin(invalid) }.isFailure)
    }
  }

  @Test
  fun rejectsPublicOrLanEnrollmentAddresses() {
    for (address in listOf("100.64.0.1", "100.127.255.254", "fd7a:115c:a1e0::1")) {
      assertTrue(isTailnetAddress(InetAddress.getByName(address)))
    }
    for (address in listOf("100.63.255.255", "100.128.0.1", "192.0.2.1", "10.0.0.1", "fd7a:115c:a1e1::1")) {
      assertFalse(isTailnetAddress(InetAddress.getByName(address)))
    }
  }

  @Test
  fun legacySessionsCannotBeRestored() {
    val saved = """{"profile":"p","origin":"https://jit.example.ts.net:8443","auth":{
      "instance":"i","login":"u","enrollment":"e","token":"","expires":123}}"""
    val failure = runCatching { Json.decodeFromString<Session>(saved) }.exceptionOrNull()
    assertTrue(failure is SerializationException)
    assertTrue(runCatching { restoreSession(saved) }.exceptionOrNull() is MissingIdentity)
  }

  @Test
  fun clientInitializationFailureIsNotMissingIdentity() {
    val saved = """{"profile":"p","origin":"https://jit.example.ts.net:8443","auth":{
      "instance":"i","login":"u","enrollment":"e","token":"","expires":123,"client_cert":"!"}}"""
    val session = restoreSession(saved)
    val failure = runCatching { session.client }.exceptionOrNull()
    assertTrue(failure != null && failure !is MissingIdentity)
  }

  @Test
  fun onlyExplicitRevocationOrExpiryEndsPairing() {
    assertTrue(pairingEnded(1008, "revoked"))
    assertTrue(pairingEnded(1008, "expired"))
    assertFalse(pairingEnded(1008, ""))
    assertFalse(pairingEnded(1008, "disabled"))
    assertFalse(pairingEnded(1001, "expired"))
  }

  @Test
  fun pauseIsOptional() {
    assertFalse(Json.decodeFromString<Inbox>("""{"requests":[]}""").notifications_paused)
    assertTrue(Json.decodeFromString<Inbox>(
        """{"requests":[],"notifications_paused":true}""").notifications_paused)
  }
}
