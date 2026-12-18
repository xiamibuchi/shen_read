package io.shenread.core.lan

import io.ktor.http.ContentType
import io.ktor.server.application.call
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.shenread.core.contracts.repository.LanEpubResourceRequest
import io.shenread.core.contracts.repository.LanEpubResourcesRepository
import io.shenread.protocol.lan.v1.EpubManifest
import io.shenread.protocol.lan.v1.EpubReadingOrder
import io.shenread.protocol.lan.v1.EpubResourceDescriptor
import io.shenread.protocol.lan.v1.EpubResourceRequest

internal fun Route.lanEpubResourcesRoutes(pairing: LanPairing, resources: LanEpubResourcesRepository) {
    get("/api/v1/library/epub/manifest") {
        call.lanPeer(pairing) ?: return@get
        val query = call.request.queryParameters
        val manifest = resources.manifest(requireNotNull(query["id"]), requireNotNull(query["revision"]))
        call.lanPeer(pairing) ?: return@get
        call.lanProto(
            EpubManifest.newBuilder().setBookId(manifest.bookId).setRevision(manifest.revision)
                .addAllReadingOrder(
                    manifest.readingOrder.map {
                        EpubReadingOrder.newBuilder().setHref(it.href).setTitle(it.title).setIndex(it.index).build()
                    },
                )
                .addAllResources(
                    manifest.resources.map {
                        EpubResourceDescriptor.newBuilder().setHref(it.href).setMediaType(it.mediaType).build()
                    },
                )
                .setMaxResourceBytes(manifest.maxResourceBytes).setMaxChapterBytes(manifest.maxChapterBytes).build(),
        )
    }
    post("/api/v1/library/epub/resource") {
        call.lanPeer(pairing) ?: return@post
        val request = call.lanProtoBody(parse = EpubResourceRequest::parseFrom)
        val resource = resources.resource(LanEpubResourceRequest(request.bookId, request.revision, request.href))
        call.lanPeer(pairing) ?: return@post
        call.response.headers.append("X-Shenread-Media-Type", resource.mediaType)
        call.response.headers.append("Content-Disposition", "attachment; filename=epub-resource.bin")
        // Raw author documents cannot be navigated at the management origin or sniffed as HTML.
        call.respondBytes(resource.bytes, ContentType.Application.OctetStream)
    }
}
