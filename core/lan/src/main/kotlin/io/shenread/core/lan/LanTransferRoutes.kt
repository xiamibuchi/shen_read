package io.shenread.core.lan

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.call
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondFile
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.LanTransferExportRequest
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.protocol.lan.v1.TransferCommitRequest
import io.shenread.protocol.lan.v1.TransferExportRequest
import io.shenread.protocol.lan.v1.TransferReceiveRequest
import io.shenread.protocol.lan.v1.TransferTaskList
import java.net.URLEncoder

internal fun Route.lanTransferRoutes(pairing: LanPairing, transfers: LanTransferEngine) {
    lanTransferRegistrationRoutes(pairing, transfers)
    lanTransferResourceRoutes(pairing, transfers)
    lanTransferActions(pairing, transfers)
}

private fun Route.lanTransferRegistrationRoutes(pairing: LanPairing, transfers: LanTransferEngine) {
    get("/api/v1/transfers") {
        val peer = call.lanPeer(pairing) ?: return@get
        call.lanProto(TransferTaskList.newBuilder().addAllTasks(transfers.list(peer.id).map { it.toProto() }).build())
    }
    post("/api/v1/transfers/exports") {
        val peer = call.lanPeer(pairing) ?: return@post
        val value = call.lanProtoBody(parse = TransferExportRequest::parseFrom)
        val request = LanTransferExportRequest(
            LanTransferKind.valueOf(value.kind),
            if (value.hasBookId()) value.bookId else null,
            value.allowPartial,
            if (value.hasSourceUrls()) value.sourceUrls.valuesList.toSet() else null,
        )
        call.lanProto(transfers.createExport(peer.id, request).toProto())
    }
    post("/api/v1/transfers/receive") {
        call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(MANIFEST_LIMIT, TransferReceiveRequest::parseFrom)
        require(request.hasManifest()) { "缺少传输清单" }
        val current = call.lanPeer(pairing) ?: return@post
        call.lanProto(
            transfers.receive(
                current.id,
                request.manifest.toModel(),
                requireApproval = current.platform == "android" && !current.autoReceiveTransfers,
                autoImport = current.platform == "android" && current.autoReceiveTransfers,
            ).toProto(),
        )
    }
    get("/api/v1/transfers/{id}") {
        val peer = call.lanPeer(pairing) ?: return@get
        val task = transfers.status(peer.id, requireNotNull(call.parameters["id"]))
        call.lanProto(task.toProto())
    }
}

private fun Route.lanTransferResourceRoutes(pairing: LanPairing, transfers: LanTransferEngine) {
    put("/api/v1/transfers/{id}/chunks/{index}") {
        val peer = call.lanPeer(pairing) ?: return@put
        val id = requireNotNull(call.parameters["id"])
        val index = requireNotNull(call.parameters["index"]?.toIntOrNull()) { "文件分块无效" }
        call.lanProto(transfers.putChunk(peer.id, id, index, call.lanBytes(CHUNK_LIMIT)).toProto())
    }
    get("/api/v1/transfers/{id}/chunks/{index}") {
        val peer = call.lanPeer(pairing) ?: return@get
        val id = requireNotNull(call.parameters["id"])
        val index = requireNotNull(call.parameters["index"]?.toIntOrNull()) { "文件分块无效" }
        call.respondBytes(transfers.readChunk(peer.id, id, index), ContentType.Application.OctetStream)
    }
    get("/api/v1/transfers/{id}/download") {
        val peer = call.lanPeer(pairing) ?: return@get
        val id = requireNotNull(call.parameters["id"])
        val file = transfers.openDownload(peer.id, id)
        val task = transfers.status(peer.id, id)
        val name = task.fileName.filterNot { it.isISOControl() || it == '/' || it == '\\' }.take(MAX_FILENAME)
        val encoded = URLEncoder.encode(name, Charsets.UTF_8.name()).replace("+", "%20")
        call.response.headers.append(
            HttpHeaders.ContentDisposition,
            "attachment; filename=\"shenread-export\"; filename*=UTF-8''$encoded",
        )
        call.respondFile(file)
    }
}

private fun Route.lanTransferActions(pairing: LanPairing, transfers: LanTransferEngine) {
    post("/api/v1/transfers/{id}/verify") {
        val peer = call.lanPeer(pairing) ?: return@post
        val id = requireNotNull(call.parameters["id"])
        transfers.verify(peer.id, id)
        call.lanProto(transfers.autoImport(peer.id, id).toProto())
    }
    post("/api/v1/transfers/{id}/preview") {
        val peer = call.lanPeer(pairing) ?: return@post
        call.lanProto(transfers.preview(peer.id, requireNotNull(call.parameters["id"])).toProto())
    }
    post("/api/v1/transfers/{id}/commit") {
        val peer = call.lanPeer(pairing) ?: return@post
        val value = call.lanProtoBody(parse = TransferCommitRequest::parseFrom)
        val request = LanTransferCommitRequest(value.previewId, LanTransferDecision.valueOf(value.decision))
        call.lanProto(transfers.commit(peer.id, requireNotNull(call.parameters["id"]), request).toProto())
    }
    post("/api/v1/transfers/{id}/cancel") {
        val peer = call.lanPeer(pairing) ?: return@post
        call.lanProto(transfers.cancel(peer.id, requireNotNull(call.parameters["id"])).toProto())
    }
}
private const val MANIFEST_LIMIT = 512 * 1024
private const val CHUNK_LIMIT = 1024 * 1024
private const val MAX_FILENAME = 160
