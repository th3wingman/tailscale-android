// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocketListener

internal fun now() = System.currentTimeMillis() / 1000
internal fun ByteArray.encoded(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(this)

internal fun signed(vararg fields: String): ByteArray {
  require(fields.none { it.isBlank() || it.any(Char::isISOControl) })
  return fields.joinToString("\n").toByteArray()
}

internal fun privateOrigin(origin: String): String {
  val label = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
  require(origin.matches(Regex("https://$label[.]$label[.]ts[.]net:8443")))
  return origin.removeSuffix(":8443")
}

@Serializable
internal class PairCode(
    val origin: String, val instance: String, val login: String, val secret: String, val expires: Long,
    @SerialName("auth_policy") val authPolicy: JitAuthPolicy,
) {
  fun enrollmentInput(decisionKey: String, transportKey: String): ByteArray =
      signed("jit-enroll-v3", origin, instance, login, secret, decisionKey, transportKey,
          authPolicy.wire)

  fun validate() {
    privateOrigin(origin)
    require(expires in (now() + 1)..(now() + 330))
    require(secret.matches(Regex("[A-Za-z0-9_-]{16,512}")))
    signed(instance, login)
    require((instance + login).none { Character.getType(it) == Character.FORMAT.toInt() })
  }
}

@Serializable
internal class Enrollment(
    val instance: String, val login: String, val enrollment: String, val token: String, val expires: Long,
    val client_cert: String,
)

// Distinguish a legacy bearer-only record from errors that might be temporary.
internal fun restoreSession(saved: String): Session {
  val record = Json.parseToJsonElement(saved)
  val auth = record.jsonObject.getValue("auth").jsonObject
  if ("client_cert" !in auth) throw MissingIdentity()
  return Json.decodeFromJsonElement<Session>(record)
}

@Serializable
internal class Session(
    val profile: String, val origin: String, val auth: Enrollment,
    // Existing paired devices use biometric-only keys. Never relax them on upgrade.
    @SerialName("auth_policy") val authPolicy: JitAuthPolicy = JitAuthPolicy.BIOMETRIC,
) {
  fun persisted(): String = Json { encodeDefaults = true }.encodeToString(this)

  @kotlinx.serialization.Transient
  private val transport = lazy {
    privateOrigin(origin)
    publicClient(auth.client_cert, auth.expires,
        observed = { observation -> observer?.invoke(observation) },
        failed = { category -> failureObserver?.invoke(category) })
  }
  @Volatile
  @kotlinx.serialization.Transient
  internal var observer: ((JitTransportObservation) -> Unit)? = null
  @Volatile
  @kotlinx.serialization.Transient
  internal var failureObserver: ((String) -> Unit)? = null
  @Volatile
  @kotlinx.serialization.Transient
  private var networkClient: OkHttpClient? = null
  val client get() = networkClient ?: transport.value

  fun networkChanged() {
    if (!transport.isInitialized()) return
    val previous = client
    // Never give new calls a connection from the old route, including one that
    // was active during eviction. Preserve an in-flight signed decision.
    networkClient = previous.freshNetworkPool()
  }

  fun close() {
    // Closing an uninitialized/invalid session must never initialize its identity.
    observer = null
    failureObserver = null
    if (!transport.isInitialized()) return
    client.dispatcher.cancelAll()
    client.connectionPool.evictAll()
    transport.value.connectionPool.evictAll()
    client.dispatcher.executorService.shutdown()
  }
}

@Serializable
internal class Review(
    val id: String, val requester: String, val origin_device: String, val instance: String,
    val access: String, val duration: String, val reason: String, val expires_at: String,
    val votes_have: Int, val votes_need: Int, val status: String, val can_approve: Boolean,
    val can_decline: Boolean, val version: String, val can_cancel: Boolean = false,
) {
  fun display(session: Session, digest: String = ""): JitReview {
    require(instance == session.auth.instance && validId(id) && version.isNotBlank())
    require(!can_cancel || (!can_decline && status == "pending"))
    return JitReview(id, requester, origin_device, instance, access, duration, reason, expires_at,
        votes_have, votes_need, status, can_approve, can_decline, digest = digest, version = version,
        canCancel = can_cancel)
  }
}

internal fun validId(id: String) = id.matches(Regex("[A-Za-z0-9_-]{1,256}"))

@Serializable internal class Inbox(val requests: List<Review>, val notifications_paused: Boolean = false)
internal class Pending(val requests: List<JitReview>, val paused: Boolean)
@Serializable private class Detail(val review: String, val challenges: List<Challenge>?)
@Serializable internal class Challenge(val action: String, val nonce: String, val expires: Long)
@Serializable internal class Outcome(val id: String, val status: String, val count: Int, val required: Int)
internal class HttpFailure(val status: Int) : IOException()

internal enum class DecisionAction(val wire: String, val prompt: String) {
  APPROVE("approve", "Approve access"),
  DECLINE("decline", "Decline access"),
  CANCEL("cancel", "Cancel your request");

  // Permissions come from the signed review terms. Never infer ownership from
  // the requester label or a missing decline action.
  fun allowed(review: JitReview): Boolean = !review.stale && review.digest.isNotEmpty() &&
      when (this) {
        APPROVE -> review.canApprove
        DECLINE -> review.canDecline && !review.canCancel
        CANCEL -> review.canCancel && !review.canDecline && review.status == "pending"
      }

  fun input(s: Session, review: JitReview, c: Challenge, note: String): ByteArray {
    require(allowed(review) && c.action == wire && c.expires > now())
    val fields = mutableListOf("jit-decision-v1", s.auth.instance, s.auth.enrollment,
        review.id, review.digest, wire, c.nonce, c.expires.toString())
    if (this == DECLINE) fields.add(note) else require(note.isEmpty())
    return signed(*fields.toTypedArray())
  }

  fun body(c: Challenge, signature: String, note: String): Map<String, String> {
    require(c.action == wire && c.expires > now())
    val body = mutableMapOf("nonce" to c.nonce, "signature" to signature)
    if (this == DECLINE) body["note"] = note else require(note.isEmpty())
    return body
  }
}

internal object JitApi {
  private fun Session.request(path: String): Request.Builder {
    if (auth.expires <= now()) throw HttpFailure(401)
    return Request.Builder().url(origin + path).header("Authorization", "Bearer " + auth.token)
        .header("X-JIT-Own-Cancel", "1")
  }

  // OkHttp upgrades the HTTPS request over TLS; the bearer never appears in a URL.
  fun listen(session: Session, listener: WebSocketListener) =
      session.client.newBuilder().callTimeout(0, TimeUnit.SECONDS)
          .pingInterval(60, TimeUnit.SECONDS).build()
          .newWebSocket(session.request("/push/v1/events").build(), listener)

  private suspend inline fun <reified T> exchange(
      client: OkHttpClient, builder: Request.Builder, body: Map<String, String>? = null,
      maxBytes: Long = 2_097_152L,
  ): T = withContext(Dispatchers.IO) {
    if (body != null) {
      builder.post(Json.encodeToString(body).toRequestBody("application/json".toMediaType()))
    }
    client.newCall(builder.build()).execute().use { response ->
      if (response.code != 200) throw HttpFailure(response.code)
      val source = checkNotNull(response.body).source()
      require(!source.request(maxBytes + 1))
      Json.decodeFromString<T>(source.readUtf8())
    }
  }

  suspend fun enroll(code: PairCode, key: String, signature: String,
      transport: String, proof: String): Enrollment {
    code.validate()
    require(key != transport)
    val url = privateOrigin(code.origin) + "/mobile/v1/enroll"
    val auth = exchange<Enrollment>(privateClient(), Request.Builder().url(url)
        .header("X-JIT-Renewal", "1"),
        mapOf("secret" to code.secret, "public_key" to key, "signature" to signature,
            "transport_key" to transport, "transport_signature" to proof))
    require(auth.instance == code.instance && auth.login == code.login)
    validateEnrollmentExpiry(auth.expires)
    clientCertificate(auth.client_cert, auth.expires)
    signed(auth.enrollment, auth.token)
    return auth
  }

  suspend fun renew(s: Session): Renewal {
    require(renewalDue(s.auth.expires))
    // Same public origin, mTLS identity and bearer as decisions; never retry via enrollment.
    return exchange(s.client, s.request("/mobile/v1/renew"), emptyMap())
  }

  suspend fun list(s: Session): Pending {
    val inbox = exchange<Inbox>(s.client, s.request("/mobile/v1/requests")
        .header("X-JIT-Notification-Policy", "1"))
    return Pending(inbox.requests.map { it.display(s) }, inbox.notifications_paused)
  }

  suspend fun history(s: Session): JitHistoryResponse =
      exchange<JitHistoryResponse>(s.client, s.request("/mobile/v1/history")
          .header("X-JIT-History-Context", "1"), maxBytes = 1_048_576L)
          .checked()

  // Read-only authenticated GET. Do not enroll, renew, sign, or submit a decision.
  suspend fun testConnection(s: Session) {
    list(s)
  }

  suspend fun detail(s: Session, id: String): Pair<JitReview, List<Challenge>> {
    require(validId(id))
    val result = exchange<Detail>(s.client, s.request("/mobile/v1/requests/" + id))
    val bytes = Base64.getUrlDecoder().decode(result.review)
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes).encoded()
    val review = Json.decodeFromString<Review>(bytes.decodeToString(throwOnInvalidSequence = true))
    require(review.id == id)
    return review.display(s, digest) to result.challenges.orEmpty()
  }

  suspend fun submit(s: Session, id: String, action: DecisionAction, c: Challenge,
      signature: String, note: String): Outcome {
    require(validId(id))
    val result = exchange<Outcome>(s.client, s.request("/mobile/v1/requests/" + id + "/" + action.wire),
        action.body(c, signature, note))
    require(result.id == id && (action == DecisionAction.CANCEL) == (result.status == "cancelled"))
    return result
  }
}
