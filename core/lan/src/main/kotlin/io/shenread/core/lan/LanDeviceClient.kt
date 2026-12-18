package io.shenread.core.lan

import com.google.gson.Gson
import com.google.gson.JsonObject
import io.shenread.core.contracts.repository.LanProgressBook
import io.shenread.core.contracts.repository.LanProgressSnapshot
import io.shenread.protocol.lan.v1.DeviceInfo
import io.shenread.protocol.lan.v1.DeviceProgressBookList
import io.shenread.protocol.lan.v1.DeviceProgressExchangeRequest
import io.shenread.protocol.lan.v1.DeviceProgressExchangeResponse
import io.shenread.protocol.lan.v1.ErrorResponse
import io.shenread.protocol.lan.v1.LibrarySession
import io.shenread.protocol.lan.v1.PairingRequest
import io.shenread.protocol.lan.v1.PairingResult
import io.shenread.protocol.lan.v1.PairingTicket
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

data class LanServerInfo(
    val id: String,
    val name: String,
    val endpoint: String,
    /** True when the host only accepts the pairing password instead of asking its owner to confirm. */
    val requiresPassword: Boolean = false,
)
data class LanClientPairing(val server: LanServerInfo, val ticket: LanPairingTicket)
data class LanClientPairingResult(val status: String, val remote: LanRemotePeer? = null)
class LanRemoteException(val status: Int, message: String, val code: String = "") : IOException(message)

/** Independent HTTP client; it never follows redirects or uses the browser/global CookieHandler. */
class LanDeviceClient(
    resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    sockets: SocketFactory? = null,
    private val normalize: (String) -> String = LanEndpoint::normalize,
) : java.io.Closeable {
    private val http = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .dns(
            Dns { hostname ->
                resolve(hostname).also { addresses ->
                    require(
                        addresses.isNotEmpty() && addresses.all {
                            it is Inet4Address && LanEndpoint.isPrivateV4(it.hostAddress.orEmpty())
                        },
                    ) { "设备地址没有解析到可用的局域网 IPv4 地址" }
                }
            },
        ).apply { sockets?.let(::socketFactory) }.build()
    fun info(endpoint: String): LanServerInfo {
        val address = normalize(endpoint)
        val response = request(address, "/api/v1/info").json
        require(
            response["app"]?.asString == "shenread" && response["protocol"]?.asInt == 1 &&
                response["platform"]?.asString == "android",
        ) { "对方不是受支持的神羊阅读设备" }
        val id = response["id"]?.asString.orEmpty()
        require(LanPairing.validDeviceId(id)) { "对方设备身份无效" }
        return LanServerInfo(
            id,
            LanPairing.checkedName(response["name"]?.asString.orEmpty()),
            address,
            response["pairingPassword"]?.asBoolean == true,
        )
    }

    fun begin(endpoint: String, code: String, self: LanIdentity): LanClientPairing {
        val server = info(endpoint)
        require(server.id != self.id) { "不能与本机配对" }
        val body = JsonObject().apply {
            addProperty("code", code)
            addProperty("name", self.name)
            addProperty("deviceId", self.id)
            addProperty("platform", "android")
        }
        val response = request(server.endpoint, "/api/v1/pairing/request", body).json
        val ticket = LanPairingTicket(response["id"]?.asString.orEmpty(), response["proof"]?.asString.orEmpty())
        require(LanPairing.validDeviceId(ticket.id) && ticket.proof.length == TOKEN_LENGTH) { "配对回执无效" }
        return LanClientPairing(server, ticket)
    }

    fun poll(pairing: LanClientPairing): LanClientPairingResult {
        val response =
            request(pairing.server.endpoint, "/api/v1/pairing/result", GSON.toJsonTree(pairing.ticket).asJsonObject)
        val status = response.json["status"]?.asString.orEmpty()
        require(status in setOf("pending", "denied", "approved")) { "配对状态无效" }
        if (status != "approved") return LanClientPairingResult(status)
        val secret = response.cookies.firstNotNullOfOrNull { header ->
            val entry = header.substringBefore(';').split('=', limit = 2)
            entry.takeIf { it.size == 2 && it[0].trim() == LanHttpServer.COOKIE }?.get(1)?.trim()
        } ?: error("对方未返回配对凭证")
        require(secret.length == TOKEN_LENGTH && secret.all { it in "0123456789abcdef" }) { "对方配对凭证无效" }
        val remote = LanRemotePeer(
            pairing.server.id,
            pairing.server.name,
            pairing.server.endpoint,
            secret,
            System.currentTimeMillis(),
            peerId = pairing.ticket.id,
        )
        return LanClientPairingResult(status, probe(remote))
    }

    fun probe(peer: LanRemotePeer, endpoint: String = peer.endpoint): LanRemotePeer {
        // A newly discovered address must prove the same application identity before receiving a saved credential.
        val server = info(endpoint)
        require(server.id == peer.id) { "设备地址对应的身份已变化，未发送保存的配对凭证" }
        val response = request(server.endpoint, "/api/v1/library/session", token = peer.token).json
        response["hostId"]?.asString?.let { require(it == peer.id) { "设备会话身份不一致" } }
        return peer.copy(
            name = server.name,
            endpoint = server.endpoint,
        )
    }

    fun reciprocal(peer: LanRemotePeer, grant: LanReciprocalGrant) {
        require(grant.id != peer.id) { "回程授权设备身份无效" }
        request(peer.endpoint, "/api/v1/pairing/reciprocal", GSON.toJsonTree(grant).asJsonObject, peer.token)
    }

    fun progressBooks(peer: LanRemotePeer): List<LanProgressBook> {
        val response = request(
            peer.endpoint,
            "/api/v1/reading-progress/books",
            token = peer.token,
            maxResponseBytes = MAX_PROGRESS_BYTES,
        ).json
        return GSON.fromJson(response["books"], Array<LanProgressBook>::class.java).toList()
    }

    fun exchangeProgress(
        peer: LanRemotePeer,
        remoteBookId: String,
        snapshot: LanProgressSnapshot,
    ): LanProgressSnapshot {
        val body = JsonObject().apply {
            addProperty("bookId", remoteBookId)
            add("snapshot", GSON.toJsonTree(snapshot))
        }
        val response = request(
            peer.endpoint,
            "/api/v1/reading-progress/exchange",
            body,
            peer.token,
            MAX_PROGRESS_BYTES,
        ).json
        return GSON.fromJson(response["snapshot"], LanProgressSnapshot::class.java)
    }

    private data class Response(val json: JsonObject, val cookies: List<String>)
    private fun request(
        endpoint: String,
        path: String,
        body: JsonObject? = null,
        token: String? = null,
        maxResponseBytes: Int = MAX_RESPONSE_BYTES,
    ): Response {
        val base = normalize(endpoint)
        val request = Request.Builder().url(base + path).header("Accept", "application/x-protobuf")
            .header("Cache-Control", "no-store")
        token?.let { request.header("Cookie", "${LanHttpServer.COOKIE}=$it") }
        body?.let {
            request.header("Origin", base).post(pairingBody(path, it))
        }
        return http.newCall(request.build()).execute().use { response ->
            val status = response.code
            val bytes = response.body.byteStream().use { input ->
                val result = ByteArrayOutputStream()
                val buffer = ByteArray(BUFFER_BYTES)
                while (result.size() <= maxResponseBytes) {
                    val read = input.read(buffer, 0, minOf(buffer.size, maxResponseBytes + 1 - result.size()))
                    if (read < 0) break
                    result.write(buffer, 0, read)
                }
                require(result.size() <= maxResponseBytes) { "设备响应过大" }
                result.toByteArray()
            }
            if (status !in HTTP_SUCCESS_START..HTTP_SUCCESS_END) {
                val failure = runCatching { ErrorResponse.parseFrom(bytes) }.getOrNull()
                val detail = failure?.error?.takeIf { it.isNotBlank() }
                val message = detail ?: when (status) {
                    401 -> "配对授权已撤销，请重新配对"
                    403 -> "对方拒绝了此请求，请检查连接地址"
                    in 300..399 -> "设备返回了重定向，未转发配对凭证"
                    else -> "设备连接失败（$status），请在对方设备查看请求状态"
                }
                throw LanRemoteException(status, message, failure?.code.orEmpty())
            }
            Response(decodeResponse(path, bytes), response.headers("Set-Cookie"))
        }
    }
    private fun pairingBody(path: String, body: JsonObject): okhttp3.RequestBody {
        val binary = when (path) {
            "/api/v1/pairing/request" -> PairingRequest.newBuilder()
                .setCode(body["code"].asString).setName(body["name"].asString)
                .setDeviceId(body["deviceId"].asString).setPlatform(body["platform"].asString).build().toByteArray()

            "/api/v1/pairing/result" -> PairingTicket.newBuilder()
                .setId(body["id"].asString).setProof(body["proof"].asString).build().toByteArray()

            "/api/v1/reading-progress/exchange" -> DeviceProgressExchangeRequest.newBuilder()
                .setBookId(body["bookId"].asString)
                .setSnapshot(GSON.fromJson(body["snapshot"], LanProgressSnapshot::class.java).toProto())
                .build().toByteArray()

            "/api/v1/pairing/reciprocal" -> io.shenread.protocol.lan.v1.ReciprocalGrant.newBuilder()
                .setId(body["id"].asString).setName(body["name"].asString).setEndpoint(body["endpoint"].asString)
                .setToken(body["token"].asString).setPeerId(body["peerId"].asString).build().toByteArray()

            else -> error("不支持的设备请求：$path")
        }
        return binary.toRequestBody(PROTOBUF)
    }
    private fun decodeResponse(path: String, bytes: ByteArray): JsonObject = when (path) {
        "/api/v1/info" -> DeviceInfo.parseFrom(bytes).let {
            JsonObject().apply {
                addProperty("app", it.app)
                addProperty("id", it.id)
                addProperty("name", it.name)
                addProperty("protocol", it.protocol)
                addProperty("platform", it.platform)
                addProperty("pairingPassword", it.pairingPassword)
            }
        }

        "/api/v1/library/session" -> LibrarySession.parseFrom(bytes).let {
            JsonObject().apply {
                addProperty("device", it.device)
                addProperty("host", it.host)
                addProperty("hostId", it.hostId)
                addProperty("id", it.id)
            }
        }

        "/api/v1/pairing/request" -> PairingTicket.parseFrom(bytes).let {
            JsonObject().apply {
                addProperty("id", it.id)
                addProperty("proof", it.proof)
            }
        }

        "/api/v1/pairing/result" -> PairingResult.parseFrom(bytes).let {
            JsonObject().apply { addProperty("status", it.status) }
        }

        "/api/v1/reading-progress/books" -> DeviceProgressBookList.parseFrom(bytes).let {
            JsonObject().apply { add("books", GSON.toJsonTree(it.booksList.map { book -> book.toModel() })) }
        }

        "/api/v1/reading-progress/exchange" -> DeviceProgressExchangeResponse.parseFrom(bytes).let {
            require(it.hasSnapshot()) { "对方未返回阅读位置" }
            JsonObject().apply { add("snapshot", GSON.toJsonTree(it.snapshot.toModel())) }
        }

        "/api/v1/pairing/reciprocal" -> io.shenread.protocol.lan.v1.RemoteDevice.parseFrom(bytes).let {
            JsonObject().apply { addProperty("id", it.id) }
        }

        else -> error("不支持的设备响应：$path")
    }
    override fun close() {
        http.dispatcher.cancelAll()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private companion object {
        const val TIMEOUT_MS = 5000
        const val CALL_TIMEOUT_MS = 7000
        const val BUFFER_BYTES = 4096
        const val MAX_RESPONSE_BYTES = 64 * 1024
        const val HTTP_SUCCESS_START = 200
        const val HTTP_SUCCESS_END = 299
        const val MAX_PROGRESS_BYTES = 2 * 1024 * 1024
        const val TOKEN_LENGTH = 64
        val GSON = Gson()
        val PROTOBUF = "application/x-protobuf".toMediaType()
    }
}
