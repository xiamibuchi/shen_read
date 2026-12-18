package io.shenread.core.lan

import io.ktor.server.application.call
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.shenread.core.contracts.repository.WebProgressChoice
import io.shenread.core.contracts.repository.WebProgressRepository
import io.shenread.core.contracts.repository.WebProgressUpdate
import io.shenread.protocol.lan.v1.OpenProgressRequest

/** The authenticated pairing identity owns its browser reading sessions. */
internal fun Route.lanProgressRoutes(pairing: LanPairing, progress: WebProgressRepository) {
    post("/api/v1/library/{id}/progress/open") {
        val peer = call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(parse = OpenProgressRequest::parseFrom)
        call.lanProto(
            progress.open(peer.id, peer.name, requireNotNull(call.parameters["id"]), request.sessionId).toProto(),
        )
    }
    get("/api/v1/library/{id}/progress") {
        val peer = call.lanPeer(pairing) ?: return@get
        call.lanProto(
            progress.state(
                peer.id,
                requireNotNull(call.parameters["id"]),
                requireNotNull(call.request.queryParameters["sessionId"]) { "缺少阅读会话" },
            ).toProto(),
        )
    }
    post("/api/v1/library/{id}/progress") {
        val peer = call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(parse = io.shenread.protocol.lan.v1.WebProgressUpdate::parseFrom)
        call.lanProto(
            progress.submit(
                peer.id,
                requireNotNull(call.parameters["id"]),
                WebProgressUpdate(
                    request.sessionId,
                    request.requestId,
                    request.sequence,
                    request.chapter,
                    request.offset,
                    request.revision,
                ),
            ).toProto(),
        )
    }
    post("/api/v1/library/{id}/progress/choose") {
        val peer = call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(parse = io.shenread.protocol.lan.v1.WebProgressChoice::parseFrom)
        call.lanProto(
            progress.choose(
                peer.id,
                requireNotNull(call.parameters["id"]),
                WebProgressChoice(
                    request.sessionId,
                    request.requestId,
                    request.sequence,
                    request.eventId,
                    request.expectedHeadsList.toSet(),
                    if (request.hasExpectedPosition()) request.expectedPosition.toModel() else null,
                ),
            ).toProto(),
        )
    }
}
