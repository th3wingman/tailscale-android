// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import okhttp3.Dns
import okhttp3.OkHttpClient

// Do not redeem a QR via public DNS, even if the same hostname serves Funnel.
internal fun isTailnetAddress(ip: InetAddress): Boolean {
  val b = ip.address
  return when (b.size) {
    4 -> b[0] == 100.toByte() && b[1].toInt() in 64..127
    16 -> b.copyOf(6).contentEquals(byteArrayOf(0xfd.toByte(), 0x7a, 0x11, 0x5c, 0xa1.toByte(), 0xe0.toByte()))
    else -> false
  }
}

private fun http() = OkHttpClient.Builder()
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .callTimeout(20, TimeUnit.SECONDS)

internal fun privateClient(): OkHttpClient = http().proxy(Proxy.NO_PROXY)
    .dns(object : Dns {
      override fun lookup(hostname: String): List<InetAddress> =
          Dns.SYSTEM.lookup(hostname).filter(::isTailnetAddress).ifEmpty { throw UnknownHostException() }
    }).build()

// A fresh SSLContext and connection pool per enrollment. Neither private enrollment
// nor a replacement session can reuse an authenticated connection or TLS ticket.
internal fun publicClient(encoded: String): OkHttpClient {
  val der = Base64.getUrlDecoder().decode(encoded)
  val leaf = CertificateFactory.getInstance("X.509")
      .generateCertificate(der.inputStream()) as X509Certificate
  require(leaf.encoded.contentEquals(der))
  leaf.checkValidity()
  val identity = ClientIdentity(leaf, JitKeys.transportKey(leaf.publicKey.encoded))
  val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
    init(null as KeyStore?)
    trustManagers.filterIsInstance<X509TrustManager>().single()
  }
  val tls = SSLContext.getInstance("TLS").apply {
    init(arrayOf(identity), arrayOf(trust), null)
  }
  val client = http().sslSocketFactory(tls.socketFactory, trust).build()
  // Abort before sending Authorization (including on WebSocket upgrade) if the
  // peer never requested our certificate. Keep OkHttp's normal hostname check.
  return client.newBuilder().hostnameVerifier { host, session ->
    client.hostnameVerifier.verify(host, session) && session.localCertificates?.firstOrNull() == leaf
  }.build()
}

private class ClientIdentity(private val leaf: X509Certificate, private val key: PrivateKey) :
    X509ExtendedKeyManager() {
  private val name = "transport"

  override fun getClientAliases(type: String?, issuers: Array<out Principal>?): Array<String>? =
      if (type == "EC") arrayOf(name) else null

  override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
      name.takeIf { types?.contains("EC") == true }

  override fun chooseEngineClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) =
      chooseClientAlias(types, issuers, null)

  override fun getCertificateChain(alias: String?) = if (alias == name) arrayOf(leaf) else null
  override fun getPrivateKey(alias: String?) = key.takeIf { alias == name }
  override fun getServerAliases(type: String?, issuers: Array<out Principal>?) = null
  override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) = null
}
