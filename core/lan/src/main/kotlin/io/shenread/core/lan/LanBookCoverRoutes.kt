package io.shenread.core.lan

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.shenread.core.contracts.repository.LanCoverCommit
import io.shenread.core.contracts.repository.LanManagementRepository
import io.shenread.protocol.lan.v1.CoverCommitRequest
import io.shenread.protocol.lan.v1.CoverPreview
import io.shenread.protocol.lan.v1.ErrorResponse
import io.shenread.protocol.lan.v1.OperationResult

internal fun Route.lanBookCoverRoutes(pairing: LanPairing, management: LanManagementRepository) {
    get("/api/v1/library/book/cover") {
        call.lanPeer(pairing) ?: return@get
        val bytes = management.cover(requireNotNull(call.request.queryParameters["id"]))
        if (bytes ==
            null
        ) {
            call.lanProto(
                ErrorResponse.newBuilder().setError("暂无封面").setCode("RESOURCE_UNAVAILABLE").build(),
                HttpStatusCode.NotFound,
            )
        } else {
            call.respondBytes(bytes, ContentType.Image.JPEG)
        }
    }
    post("/api/v1/library/book/cover/preview") {
        val peer = call.lanPeer(pairing) ?: return@post
        val query = call.request.queryParameters
        val preview = management.prepareCover(
            peer.id,
            requireNotNull(query["id"]),
            requireNotNull(query["version"]),
            call.lanBytes(MAX_COVER_BYTES),
        )
        call.lanProto(
            CoverPreview.newBuilder().setToken(preview.token).setWidth(preview.width).setHeight(preview.height).build(),
        )
    }
    get("/api/v1/library/book/cover/preview") {
        val peer = call.lanPeer(pairing) ?: return@get
        val token = requireNotNull(call.request.queryParameters["token"])
        call.respondBytes(management.coverPreview(peer.id, token), ContentType.Image.JPEG)
    }
    post("/api/v1/library/book/cover/commit") {
        val peer = call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(parse = CoverCommitRequest::parseFrom)
        management.commitCover(
            peer.id,
            LanCoverCommit(request.id, request.version, if (request.hasToken()) request.token else null, request.reset),
        )
        call.lanProto(OperationResult.newBuilder().setSaved(true).build())
    }
}

private const val MAX_COVER_BYTES = 8 * 1024 * 1024
