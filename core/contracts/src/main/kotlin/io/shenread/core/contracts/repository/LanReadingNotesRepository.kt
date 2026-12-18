package io.shenread.core.contracts.repository

import io.shenread.core.model.book.ReadingLocator

/** Mutations compare book identity, content revision and the complete note in one database transaction. */
interface LanReadingNotesRepository {
    suspend fun list(bookId: String, chapter: Int, revision: String): LanReadingNotes
    suspend fun create(request: LanNoteCreate, locator: ReadingLocator): LanReadingNote
    suspend fun update(request: LanNoteEdit): LanReadingNote
    suspend fun delete(request: LanNoteEdit)
}

data class LanReadingNotes(val items: List<LanReadingNote>, val bookVersion: String, val limited: Boolean = false)

data class LanReadingNote(
    val id: Long,
    val kind: String,
    val chapter: Int,
    val title: String,
    val offset: Long,
    val endOffset: Long?,
    val quote: String,
    val note: String?,
    val colorIndex: Int,
    val version: String,
    val locator: ReadingLocator?,
    val jumpable: Boolean = false,
    val exact: Boolean = false,
)

data class LanNoteCreate(
    val bookId: String,
    val revision: String,
    val bookVersion: String,
    val kind: String,
    val chapter: Int,
    val offset: Long,
    val endOffset: Long? = null,
    val quote: String = "",
    val note: String? = null,
    val colorIndex: Int = 0,
)

data class LanNoteEdit(
    val bookId: String,
    val revision: String,
    val bookVersion: String,
    /** The chapter currently displayed by the client, whose revision it submits. */
    val chapter: Int,
    val id: Long,
    val kind: String,
    val version: String,
    val note: String? = null,
    val colorIndex: Int = 0,
)
