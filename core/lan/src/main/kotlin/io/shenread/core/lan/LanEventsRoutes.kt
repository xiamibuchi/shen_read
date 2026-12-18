package io.shenread.core.lan

import io.ktor.server.application.call
import io.ktor.server.routing.Route
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.shenread.core.contracts.repository.LanEventTopics
import io.shenread.core.contracts.repository.LanEventsRepository
import io.shenread.protocol.lan.v1.EventBatch
import io.shenread.protocol.lan.v1.EventChange
import io.shenread.protocol.lan.v1.EventSubscription
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeout

internal fun Route.lanEventsRoutes(pairing: LanPairing, events: LanEventsRepository) {
    webSocket("/api/v1/events/ws") {
        val host = call.request.headers["Host"].orEmpty()
        if (call.request.headers["Origin"] != "http://$host") {
            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "请求来源无效"))
            return@webSocket
        }
        val token = call.request.cookies[LanHttpServer.COOKIE]
        val job = currentCoroutineContext().job
        val peer = try {
            pairing.authorizeRequest(token, job)
        } catch (_: LanAuthorizationException) {
            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "设备未授权"))
            return@webSocket
        }
        val frame = withTimeout(10_000) { incoming.receive() }
        require(frame is Frame.Binary && frame.data.size <= SUBSCRIPTION_LIMIT) { "变化订阅格式无效" }
        val subscription = EventSubscription.parseFrom(frame.readBytes())
        val topics = subscription.topicsList.toSet()
        require(topics.isNotEmpty() && topics.all { it in LanEventTopics.ALL }) { "变化订阅类型无效" }
        var cursor = if (subscription.hasCursor()) subscription.cursor else null
        val bookId = if (subscription.hasBookId()) subscription.bookId else null
        while (true) {
            val batch = events.poll(cursor, topics, bookId)
            require(pairing.authorizeRequest(token, job).id == peer.id) { "配对身份已变化" }
            val message = EventBatch.newBuilder().setCursor(batch.cursor).setReset(batch.reset)
            batch.changes.forEach { change ->
                message.addChanges(EventChange.newBuilder().setTopic(change.topic).addAllBookIds(change.bookIds))
            }
            outgoing.send(Frame.Binary(true, message.build().toByteArray()))
            cursor = batch.cursor
        }
    }
}

private const val SUBSCRIPTION_LIMIT = 16 * 1024
