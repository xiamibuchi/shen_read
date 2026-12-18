package io.shenread.core.lan

import io.ktor.server.application.call
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.shenread.core.contracts.repository.LanCatalogRepository
import io.shenread.core.contracts.repository.LanCatalogRequest
import io.shenread.core.contracts.repository.LanCatalogSelection
import io.shenread.protocol.lan.v1.CatalogReceipt
import io.shenread.protocol.lan.v1.CatalogSelection
import io.shenread.protocol.lan.v1.CatalogStartRequest
import io.shenread.protocol.lan.v1.CatalogTaskId

internal fun Route.lanCatalogRoutes(pairing: LanPairing, catalog: LanCatalogRepository) {
    post("/api/v1/search/start") {
        val peer = call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(MAX_REQUEST, CatalogStartRequest::parseFrom)
        call.lanProto(
            catalog.start(
                peer.id,
                LanCatalogRequest(
                    request.keyword,
                    if (request.hasSourceUrls()) request.sourceUrls.valuesList.toSet() else null,
                    if (request.hasTimeoutSeconds()) request.timeoutSeconds else DEFAULT_SOURCE_TIMEOUT,
                ),
            ).toProto(),
        )
    }
    get("/api/v1/search/task") {
        val peer = call.lanPeer(pairing) ?: return@get
        call.lanProto(catalog.task(peer.id, requireNotNull(call.request.queryParameters["id"])).toProto())
    }
    post("/api/v1/search/cancel") {
        val peer = call.lanPeer(pairing) ?: return@post
        call.lanProto(catalog.cancel(peer.id, call.lanProtoBody(parse = CatalogTaskId::parseFrom).id).toProto())
    }
    post("/api/v1/search/detail") {
        val peer = call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(parse = CatalogSelection::parseFrom)
        call.lanProto(catalog.detail(peer.id, LanCatalogSelection(request.taskId, request.hitId)).toProto())
    }
    post("/api/v1/search/add") {
        val peer = call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(parse = CatalogSelection::parseFrom)
        val receipt = catalog.add(peer.id, LanCatalogSelection(request.taskId, request.hitId))
        call.lanProto(CatalogReceipt.newBuilder().setBookId(receipt.bookId).setExisting(receipt.existing).build())
    }
}

private const val MAX_REQUEST = 512 * 1024
private const val DEFAULT_SOURCE_TIMEOUT = 20L
