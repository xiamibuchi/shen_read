package io.shenread.core.lan

import io.ktor.server.application.call
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.shenread.core.contracts.repository.*
import io.shenread.protocol.lan.v1.CreateLibraryGroupRequest
import io.shenread.protocol.lan.v1.GroupLibraryBooksRequest
import io.shenread.protocol.lan.v1.LibraryGroup
import io.shenread.protocol.lan.v1.LibraryGroupList
import io.shenread.protocol.lan.v1.OperationResult
import io.shenread.protocol.lan.v1.RemoveLibraryBooksRequest
import io.shenread.protocol.lan.v1.SourceBatchRequest
import io.shenread.protocol.lan.v1.SourceCheckRequest
import io.shenread.protocol.lan.v1.SourceDebugRequest
import io.shenread.protocol.lan.v1.SourceExportRequest
import io.shenread.protocol.lan.v1.SourceHistory
import io.shenread.protocol.lan.v1.SourceImportCommitRequest
import io.shenread.protocol.lan.v1.SourceImportReceipt
import io.shenread.protocol.lan.v1.SourceJson
import io.shenread.protocol.lan.v1.SourceSaveRequest
import io.shenread.protocol.lan.v1.SourceTaskId
import io.shenread.protocol.lan.v1.UpdateLibraryBookRequest

internal fun Route.lanManagementRoutes(pairing: LanPairing, management: LanManagementRepository) {
    lanShelfRoutes(pairing, management)
    lanBookCoverRoutes(pairing, management)
    lanSourceRoutes(pairing, management)
    lanDiagnosticRoutes(pairing, management)
}

private fun Route.lanShelfRoutes(pairing: LanPairing, management: LanManagementRepository) {
    get("/api/v1/library/groups") {
        call.lanPeer(pairing) ?: return@get
        val groups = management.groups().map { LibraryGroup.newBuilder().setId(it.id).setName(it.name).build() }
        call.lanProto(LibraryGroupList.newBuilder().addAllItems(groups).build())
    }
    post("/api/v1/library/groups/create") {
        call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(parse = CreateLibraryGroupRequest::parseFrom)
        val group = management.createGroup(request.name)
        call.lanProto(LibraryGroup.newBuilder().setId(group.id).setName(group.name).build())
    }
    post("/api/v1/library/book/update") {
        call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(parse = UpdateLibraryBookRequest::parseFrom)
        call.lanProto(
            management.updateBook(
                LanBookUpdate(request.id, request.version, request.name, request.author, request.groupId),
            ).toProto(),
        )
    }
    post("/api/v1/library/book/remove") {
        call.lanPeer(pairing) ?: return@post
        management.removeBooks(call.lanProtoBody(parse = RemoveLibraryBooksRequest::parseFrom).idsList)
        call.lanProto(OperationResult.newBuilder().setRemoved(true).build())
    }
    post("/api/v1/library/book/group") {
        call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(BATCH_LIMIT, GroupLibraryBooksRequest::parseFrom)
        management.groupBooks(LanBookGroupUpdate(request.booksMap, request.groupId))
        call.lanProto(OperationResult.newBuilder().setUpdated(true).build())
    }
}

private fun Route.lanSourceRoutes(pairing: LanPairing, management: LanManagementRepository) {
    get("/api/v1/sources") {
        call.lanPeer(pairing) ?: return@get
        val params = call.request.queryParameters
        call.lanProto(
            management.sources(
                params["q"].orEmpty(),
                params["page"]?.toIntOrNull() ?: 0,
                params["pageSize"]?.toIntOrNull() ?: DEFAULT_PAGE_SIZE,
            ).toProto(),
        )
    }
    get("/api/v1/sources/detail") {
        call.lanPeer(pairing) ?: return@get
        call.lanProto(management.sourceDetail(requireNotNull(call.request.queryParameters["url"])).toProto())
    }
    get("/api/v1/sources/history") {
        call.lanPeer(pairing) ?: return@get
        val history = management.sourceHistory(requireNotNull(call.request.queryParameters["url"]))
        call.lanProto(SourceHistory.newBuilder().setHistory(history).build())
    }
    post("/api/v1/sources/save") {
        call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(SOURCE_JSON_LIMIT, SourceSaveRequest::parseFrom)
        call.lanProto(management.saveSource(LanSourceSave(request.url, request.json, request.version)).toProto())
    }
    post("/api/v1/sources/batch") {
        call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(BATCH_LIMIT, SourceBatchRequest::parseFrom)
        management.batchSources(
            LanSourceBatch(request.urlsList.toSet(), request.action, if (request.hasGroup()) request.group else null),
        )
        call.lanProto(OperationResult.newBuilder().setUpdated(true).build())
    }
    post("/api/v1/sources/export") {
        call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(BATCH_LIMIT, SourceExportRequest::parseFrom)
        val urls = if (request.hasUrls()) request.urls.valuesList.toSet() else null
        call.lanProto(SourceJson.newBuilder().setJson(management.exportSources(urls)).build())
    }
    post("/api/v1/sources/import/preview") {
        val peer = call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(SOURCE_JSON_LIMIT, SourceJson::parseFrom)
        call.lanProto(management.previewSources(peer.id, request.json).toProto())
    }
    post("/api/v1/sources/import/commit") {
        val peer = call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(parse = SourceImportCommitRequest::parseFrom)
        val receipt = management.commitSources(peer.id, request.id, request.overwrite)
        val result = SourceImportReceipt.newBuilder().setAdded((receipt["added"] as Number).toInt())
            .setUpdated((receipt["updated"] as Number).toInt())
        (receipt["safetyId"] as? String)?.let(result::setSafetyId)
        call.lanProto(result.build())
    }
}

private fun Route.lanDiagnosticRoutes(pairing: LanPairing, management: LanManagementRepository) {
    post("/api/v1/sources/check") {
        val peer = call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(BATCH_LIMIT, SourceCheckRequest::parseFrom)
        call.lanProto(
            management.checkSources(
                peer.id,
                LanSourceCheck(
                    request.urlsList.toSet(),
                    if (request.hasKeyword()) request.keyword else "斗破苍穹",
                    if (request.hasTimeoutSeconds()) request.timeoutSeconds else DEFAULT_SOURCE_TIMEOUT,
                    if (request.hasStages()) {
                        request.stages.valuesList.toSet()
                    } else {
                        setOf(
                            "SEARCH",
                            "INFO",
                            "TOC",
                            "CONTENT",
                        )
                    },
                    request.bookUrl,
                ),
            ).toProto(),
        )
    }
    post("/api/v1/sources/debug") {
        val peer = call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(BATCH_LIMIT, SourceDebugRequest::parseFrom)
        call.lanProto(
            management.debugSource(
                peer.id,
                LanSourceDebug(
                    request.url,
                    request.stage,
                    request.input,
                    request.rule,
                    request.payload,
                    if (request.hasTimeout()) request.timeout else DEFAULT_SOURCE_TIMEOUT,
                ),
            ).toProto(),
        )
    }
    get("/api/v1/sources/tasks") {
        val peer = call.lanPeer(pairing) ?: return@get
        call.lanProto(management.task(peer.id, requireNotNull(call.request.queryParameters["id"])).toProto())
    }
    post("/api/v1/sources/tasks/cancel") {
        val peer = call.lanPeer(pairing) ?: return@post
        call.lanProto(management.cancelTask(peer.id, call.lanProtoBody(parse = SourceTaskId::parseFrom).id).toProto())
    }
}

private const val DEFAULT_PAGE_SIZE = 30
private const val DEFAULT_SOURCE_TIMEOUT = 20L
private const val BATCH_LIMIT = 4 * 1024 * 1024
private const val SOURCE_JSON_LIMIT = 24 * 1024 * 1024
