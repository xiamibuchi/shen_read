package io.shenread.core.lan

import io.ktor.server.application.call
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.shenread.core.contracts.repository.LanProgressSnapshot
import io.shenread.core.contracts.repository.LanReadingProgressRepository
import io.shenread.protocol.lan.v1.DeviceProgressBookList
import io.shenread.protocol.lan.v1.DeviceProgressExchangeRequest
import io.shenread.protocol.lan.v1.DeviceProgressExchangeResponse

/** Remote requests can exchange candidates only for locally enabled, already-associated books. */
internal fun Route.lanReadingProgressRoutes(pairing: LanPairing, progress: LanReadingProgressRepository) {
    get("/api/v1/reading-progress/books") {
        val peer = call.lanPeer(pairing) ?: return@get
        require(peer.platform == "android" && peer.deviceId != null) { "请使用已配对的神羊阅读设备" }
        call.lanProto(DeviceProgressBookList.newBuilder().addAllBooks(progress.books().map { it.toProto() }).build())
    }
    post("/api/v1/reading-progress/exchange") {
        val peer = call.lanPeer(pairing) ?: return@post
        require(peer.platform == "android") { "请使用已配对的神羊阅读设备" }
        val device = requireNotNull(peer.deviceId) { "设备缺少稳定身份" }
        val request = call.lanProtoBody(PROGRESS_BODY_LIMIT, DeviceProgressExchangeRequest::parseFrom)
        require(request.hasSnapshot()) { "缺少阅读位置" }
        val snapshot = progress.receive(device, request.bookId, request.snapshot.toModel())
        call.lanProto(DeviceProgressExchangeResponse.newBuilder().setSnapshot(snapshot.toProto()).build())
    }
}

private const val PROGRESS_BODY_LIMIT = 2 * 1024 * 1024
