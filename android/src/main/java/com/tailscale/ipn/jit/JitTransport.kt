// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import java.io.IOException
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
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import okhttp3.Call
import okhttp3.Connection
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.EventListener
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

internal fun observedTransport(address: InetAddress?, proxy: Proxy.Type): String {
  if (proxy != Proxy.Type.DIRECT) return "Proxy"
  if (address == null) return "Unknown"
  if (isTailnetAddress(address)) return "Direct tailnet"
  val bytes = address.address
  val uniqueLocal = bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc
  if (uniqueLocal || address.isAnyLocalAddress || address.isLoopbackAddress ||
      address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return "Unknown"
  // The paired *.ts.net public HTTPS listener is served by Funnel. This label
  // describes the actual remote route, not whether an Android VPN is enabled.
  return "Public (Funnel)"
}

internal fun OkHttpClient.freshNetworkPool(): OkHttpClient {
  val replacement = newBuilder().connectionPool(ConnectionPool()).build()
  connectionPool.evictAll()
  return replacement
}

private fun http() = OkHttpClient.Builder()
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .callTimeout(20, TimeUnit.SECONDS)

internal fun privateClient(): OkHttpClient = http().proxy(Proxy.NO_PROXY)
    .dns(object : Dns {
      override fun lookup(hostname: String): List<InetAddress> =
          Dns.SYSTEM.lookup(hostname).filter(::isTailnetAddress).ifEmpty { throw UnknownHostException() }
    }).build()

internal fun clientCertificate(encoded: String, expires: Long, at: Long = now()): X509Certificate {
  require(encoded.length <= 32_768 && expires > at && expires <= Long.MAX_VALUE / 1000)
  val der = Base64.getUrlDecoder().decode(encoded)
  val leaf = CertificateFactory.getInstance("X.509")
      .generateCertificate(der.inputStream()) as X509Certificate
  require(leaf.encoded.contentEquals(der))
  leaf.checkValidity(Date(at * 1000))
  require(leaf.notAfter.time == expires * 1000)
  require(leaf.basicConstraints == -1 && leaf.keyUsage?.firstOrNull() == true)
  require(leaf.extendedKeyUsage?.contains("1.3.6.1.5.5.7.3.2") == true)
  return leaf
}

// A fresh SSLContext and connection pool per enrollment. Neither private enrollment
// nor a replacement session can reuse an authenticated connection or TLS ticket.
internal fun publicClient(
    encoded: String, expires: Long, observed: (JitTransportObservation) -> Unit = {},
    failed: (String) -> Unit = {},
): OkHttpClient {
  val leaf = clientCertificate(encoded, expires)
  val identity = ClientIdentity(leaf, JitKeys.transportKey(leaf.publicKey.encoded))
  val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
    init(null as KeyStore?)
    trustManagers.filterIsInstance<X509TrustManager>().single()
  }
  val tls = SSLContext.getInstance("TLS").apply {
    init(arrayOf(identity), arrayOf(trust), null)
  }
  val client = http().sslSocketFactory(tls.socketFactory, trust)
      .eventListenerFactory {
        object : EventListener() {
          override fun connectionAcquired(call: Call, connection: Connection) {
            val route = connection.route()
            val handshake = connection.handshake() ?: return
            observed(JitTransportObservation(
                host = route.address.url.host,
                address = route.socketAddress.address?.hostAddress.orEmpty(),
                port = route.socketAddress.port,
                transport = observedTransport(route.socketAddress.address, route.proxy.type()),
                tls = handshake.tlsVersion.javaName))
          }
          override fun callFailed(call: Call, ioe: IOException) {
            failed(diagnosticFailure(ioe))
          }
        }
      }
      .addInterceptor { chain ->
        // Check even for a reused pool connection. Never send an expired identity.
        if (expires <= now()) throw IOException("Device identity expired")
        val response = chain.proceed(chain.request())
        if (expires <= now()) {
          response.close()
          throw IOException("Device identity expired")
        }
        response
      }.build()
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
