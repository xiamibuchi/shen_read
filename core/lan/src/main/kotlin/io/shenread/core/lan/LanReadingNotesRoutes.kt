package io.shenread.core.lan

import io.ktor.server.application.call
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.shenread.core.contracts.repository.LanNoteCreate
import io.shenread.core.contracts.repository.LanNoteEdit
import io.shenread.protocol.lan.v1.CreateReadingNoteRequest
import io.shenread.protocol.lan.v1.EditReadingNoteRequest
import io.shenread.protocol.lan.v1.OperationResult
import io.shenread.protocol.lan.v1.ReadingNotes

internal fun Route.lanReadingNotesRoutes(pairing: LanPairing, notes: LanReadingNotesService) {
    get("/api/v1/library/notes") {
        call.lanPeer(pairing) ?: return@get
        val query = call.request.queryParameters
        val result = notes.list(
            requireNotNull(query["id"]),
            requireNotNull(query["chapter"]?.toIntOrNull()),
            requireNotNull(query["revision"]),
        )
        call.lanProto(
            ReadingNotes.newBuilder().addAllItems(result.items.map { it.toProto() })
                .setBookVersion(result.bookVersion).setLimited(result.limited).build(),
        )
    }
    post("/api/v1/library/notes/create") {
        call.lanPeer(pairing) ?: return@post
        val value = call.lanProtoBody(NOTES_BODY_LIMIT, CreateReadingNoteRequest::parseFrom)
        val request = LanNoteCreate(
            value.bookId, value.revision, value.bookVersion, value.kind, value.chapter, value.offset,
            if (value.hasEndOffset()) value.endOffset else null, value.quote,
            if (value.hasNote()) value.note else null, value.colorIndex,
        )
        call.lanProto(notes.create(request).toProto())
    }
    post("/api/v1/library/notes/update") {
        call.lanPeer(pairing) ?: return@post
        val value = call.lanProtoBody(NOTES_BODY_LIMIT, EditReadingNoteRequest::parseFrom)
        call.lanProto(notes.update(value.toModel()).toProto())
    }
    post("/api/v1/library/notes/delete") {
        call.lanPeer(pairing) ?: return@post
        notes.delete(call.lanProtoBody(parse = EditReadingNoteRequest::parseFrom).toModel())
        call.lanProto(OperationResult.newBuilder().setRemoved(true).build())
    }
}

private const val NOTES_BODY_LIMIT = 64 * 1024

private fun EditReadingNoteRequest.toModel() = LanNoteEdit(
    bookId, revision, bookVersion, chapter, id, kind, version, if (hasNote()) note else null, colorIndex,
)
