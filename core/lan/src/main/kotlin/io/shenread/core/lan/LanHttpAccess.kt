package io.shenread.core.lan

import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.MessageLite
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondBytes
import io.ktor.util.AttributeKey
import io.ktor.utils.io.readAvailable
import io.shenread.protocol.lan.v1.ErrorResponse
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import java.io.ByteArrayOutputStream

internal suspend fun ApplicationCall.lanProto(value: MessageLite, status: HttpStatusCode = HttpStatusCode.OK) =
    respondBytes(value.toByteArray(), ContentType.parse("application/x-protobuf"), status)

internal suspend fun <T> ApplicationCall.lanProtoBody(limit: Int = LAN_CONTROL_LIMIT, parse: (ByteArray) -> T): T {
    require(request.headers["Content-Type"]?.substringBefore(';') == "application/x-protobuf") {
        "请求格式应为 Protobuf"
    }
    return try {
        parse(lanBytes(limit))
    } catch (error: InvalidProtocolBufferException) {
        throw IllegalArgumentException("请求内容格式无效", error)
    }
}

internal suspend fun ApplicationCall.lanPeer(pairing: LanPairing): LanPeer? {
    val token = request.cookies[LanHttpServer.COOKIE]
    val job = currentCoroutineContext().job
    return try {
        pairing.authorizeRequest(token, job).also {
            attributes.put(LAN_AUTHORIZATION, LanHttpAuthorization(pairing, token, job))
        }
    } catch (error: LanAuthorizationException) {
        lanProto(
            ErrorResponse.newBuilder().setError(error.message.orEmpty()).setCode("DEVICE_UNAUTHORIZED").build(),
            HttpStatusCode.Unauthorized,
        )
        null
    }
}

internal suspend fun ApplicationCall.lanBytes(limit: Int): ByteArray {
    require(request.headers["Content-Length"]?.toLongOrNull()?.let { it <= limit } != false) { "请求内容过大" }
    val channel = receiveChannel()
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(minOf(limit + 1, LAN_READ_BUFFER))
    while (true) {
        val count = channel.readAvailable(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
        if (count < 0) break
        output.write(buffer, 0, count)
        require(output.size() <= limit) { "请求内容过大" }
    }
    attributes.getOrNull(LAN_AUTHORIZATION)?.let { auth ->
        auth.pairing.authorizeRequest(auth.token, auth.job)
    }
    return output.toByteArray()
}

private data class LanHttpAuthorization(val pairing: LanPairing, val token: String?, val job: Job)
private val LAN_AUTHORIZATION = AttributeKey<LanHttpAuthorization>("shenread-lan-request-authorization")
private const val LAN_READ_BUFFER = 16 * 1024
internal const val LAN_CONTROL_LIMIT = 16 * 1024
