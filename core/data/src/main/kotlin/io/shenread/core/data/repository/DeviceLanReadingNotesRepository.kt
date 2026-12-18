package io.shenread.core.data.repository

import android.content.Context
import androidx.room.withTransaction
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.LanNoteCreate
import io.shenread.core.contracts.repository.LanNoteEdit
import io.shenread.core.contracts.repository.LanReadingNote
import io.shenread.core.contracts.repository.LanReadingNotes
import io.shenread.core.contracts.repository.LanReadingNotesRepository
import io.shenread.core.data.localbook.EpubCorrectionFiles
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookmarkEntity
import io.shenread.core.database.entity.HighlightEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.Bookmark
import io.shenread.core.model.book.ChapterContent
import io.shenread.core.model.book.LocalEpub
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.book.ReadingSource
import io.shenread.core.model.book.locatorAt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Uses the same tables as phone annotations; SQLite serializes every snapshot comparison and write. */
@Singleton
class DeviceLanReadingNotesRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
    private val local: ManagedLocalBookRepository,
    private val chapterSources: ChapterSourceRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
) : LanReadingNotesRepository {
    private val gson = Gson()

    override suspend fun list(bookId: String, chapter: Int, revision: String): LanReadingNotes = withContext(io) {
        database.withTransaction {
            val version = checkedIdentity(bookId, chapter, revision)
            val marks = database.bookmarkDao().getByBook(bookId).map(::bookmark)
            val lines = database.highlightDao().getByBook(bookId).map(::highlight)
            val book = requireNotNull(database.bookDao().getByUrl(bookId))
            val items = (marks + lines).sortedWith(compareBy({ it.chapter }, { it.offset }, { it.id })).map { note ->
                val anchor = note.locator
                val target = database.chapterDao().getChapter(bookId, note.chapter)
                val sourceKey = ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.bookUrl })
                note.copy(
                    jumpable = !book.origin.startsWith("loc_book") && anchor != null &&
                        anchor.sourceKey == sourceKey &&
                        anchor.chapterUrl != null && anchor.chapterUrl == target?.url &&
                        anchor.chapterTitle == target?.title,
                )
            }
            LanReadingNotes(items.take(MAX_NOTES), version, items.size > MAX_NOTES)
        }
    }

    override suspend fun create(request: LanNoteCreate, locator: ReadingLocator): LanReadingNote = withContext(io) {
        checkedInput(request.kind, request.note, request.colorIndex)
        require(request.offset in 0..Int.MAX_VALUE.toLong()) { "标记位置超出支持范围" }
        database.withTransaction {
            require(checkedIdentity(request.bookId, request.chapter, request.revision) == request.bookVersion) {
                "图书或正文已变化，请重新载入书签与批注"
            }
            val anchor = checkedAnchor(request, locator)
            val title =
                anchor.chapterTitle
                    ?: database.chapterDao().getChapter(request.bookId, request.chapter)?.title.orEmpty()
            if (request.kind == BOOKMARK) {
                require(database.bookmarkDao().exists(request.bookId, request.chapter, request.offset.toInt()) == 0) {
                    "此位置已有书签，请刷新列表后编辑"
                }
                val row = BookmarkEntity(
                    bookUrl = request.bookId,
                    chapterIndex = request.chapter,
                    chapterTitle = title,
                    charOffset = request.offset.toInt(),
                    note = cleanNote(request.note),
                    createdAt = System.currentTimeMillis(),
                    locatorJson = gson.toJson(anchor),
                )
                val added = database.bookmarkDao().insert(row)
                bookmark(row.copy(id = added))
            } else {
                val end = requireNotNull(request.endOffset)
                require(end > request.offset && end <= Int.MAX_VALUE) { "请选择有效文字范围" }
                val row = HighlightEntity(
                    bookUrl = request.bookId,
                    chapterIndex = request.chapter,
                    startOffset = if (anchor.epub == null) request.offset.toInt() else 0,
                    endOffset = if (anchor.epub == null) end.toInt() else (end - request.offset).toInt(),
                    colorIndex = request.colorIndex,
                    note = cleanNote(request.note),
                    createdAt = System.currentTimeMillis(),
                    locatorJson = gson.toJson(anchor),
                )
                val added = database.highlightDao().upsert(row)
                highlight(row.copy(id = added))
            }
        }
    }

    private suspend fun checkedAnchor(request: LanNoteCreate, locator: ReadingLocator): ReadingLocator {
        val id = BookId(request.bookId)
        val book = requireNotNull(database.bookDao().getByUrl(request.bookId))
        val raw = if (book.origin == "loc_book:epub") {
            null
        } else {
            if (book.origin.startsWith("loc_book")) {
                local.content(id, request.chapter, request.offset)
            } else {
                chapterSources.cached(id, request.chapter)
            }
        }
        if (raw == null) {
            require(book.origin == "loc_book:epub" && locator.epub != null && locator.revision == request.revision) {
                "标记位置暂时无法验证，请重新打开图书"
            }
            return locator
        }
        val at = request.offset - raw.windowOffset
        val defaultEnd = (request.offset + DEFAULT_QUOTE).coerceAtMost(raw.windowOffset + raw.originalText.length)
        val end = (request.endOffset ?: defaultEnd) - raw.windowOffset
        require(at in 0..raw.originalText.length.toLong() && end in at..raw.originalText.length.toLong()) {
            "选中文字已超出正文窗口，请重新选择"
        }
        return raw.copy(text = raw.originalText, applyReplacements = false).locatorAt(at.toInt(), end.toInt())
    }

    override suspend fun update(request: LanNoteEdit): LanReadingNote = withContext(io) {
        checkedInput(request.kind, request.note, request.colorIndex)
        database.withTransaction {
            checkEdit(request)
            if (request.kind == BOOKMARK) {
                val row = requireNotNull(database.bookmarkDao().getById(request.bookId, request.id)) { "书签已不存在" }
                require(hash(gson.toJson(row)) == request.version) { CONFLICT }
                database.bookmarkDao().updateNote(request.bookId, request.id, cleanNote(request.note))
                bookmark(row.copy(note = cleanNote(request.note)))
            } else {
                val row = requireNotNull(
                    database.highlightDao().getById(request.id)?.takeIf {
                        it.bookUrl ==
                            request.bookId
                    },
                ) {
                    "批注已不存在"
                }
                require(hash(gson.toJson(row)) == request.version) { CONFLICT }
                val updated = row.copy(note = cleanNote(request.note), colorIndex = request.colorIndex)
                database.highlightDao().upsert(updated)
                highlight(updated)
            }
        }
    }

    override suspend fun delete(request: LanNoteEdit) = withContext(io) {
        checkedInput(request.kind, null, 0)
        database.withTransaction {
            checkEdit(request)
            if (request.kind == BOOKMARK) {
                val row = requireNotNull(database.bookmarkDao().getById(request.bookId, request.id)) { "书签已不存在" }
                require(hash(gson.toJson(row)) == request.version) { CONFLICT }
                database.bookmarkDao().deleteById(request.id)
            } else {
                val row = requireNotNull(
                    database.highlightDao().getById(request.id)?.takeIf {
                        it.bookUrl ==
                            request.bookId
                    },
                ) {
                    "批注已不存在"
                }
                require(hash(gson.toJson(row)) == request.version) { CONFLICT }
                database.highlightDao().deleteById(request.id)
            }
        }
    }

    private suspend fun checkEdit(request: LanNoteEdit) {
        require(request.id > 0 && request.version.isNotBlank()) { "请选择有效书签或批注" }
        require(checkedIdentity(request.bookId, request.chapter, request.revision) == request.bookVersion) {
            "图书或正文已变化，请重新载入书签与批注"
        }
    }

    private suspend fun checkedIdentity(id: String, chapter: Int, revision: String): String {
        require(chapter >= 0 && revision.isNotBlank()) { "图书版本或章节无效" }
        val book = requireNotNull(database.bookDao().getByUrl(id)) { "图书已不存在" }
        require(database.bookshelfDao().get(id)?.archived != true) { "图书已移出书架，请重新打开" }
        val current = if (book.origin == "loc_book:epub") {
            val row = requireNotNull(database.localPublicationDao().get(id)) { "EPUB 已不存在" }
            val path = File(File(File(context.filesDir, "local-publications"), row.rawHash), "archive.zip")
            EpubCorrectionFiles.revisions(LocalEpub(path.path, row.rawHash)).last()
        } else if (book.origin.startsWith("loc_book")) {
            requireNotNull(database.localDocumentDao().get(id)) { "图书正文已不存在" }.revision
        } else {
            val cached = requireNotNull(chapterSources.cached(BookId(id), chapter)) { "正文缓存已变化，请重新打开本章" }
            webRevision(cached)
        }
        require(current == revision) { "正文版本已变化，请重新打开图书" }
        return hash(gson.toJson(listOf(book.bookUrl, book.origin, book.sourceBookUrl, book.name, book.author, current)))
    }

    private fun bookmark(row: BookmarkEntity): LanReadingNote {
        val anchor = locator(row.locatorJson)
        return LanReadingNote(
            row.id, BOOKMARK, row.chapterIndex, row.chapterTitle, row.charOffset.toLong(), null,
            anchor?.quote.orEmpty(), row.note, 0, hash(gson.toJson(row)), anchor,
        )
    }

    private fun highlight(row: HighlightEntity): LanReadingNote {
        val anchor = locator(row.locatorJson)
        return LanReadingNote(
            row.id, HIGHLIGHT, row.chapterIndex, anchor?.chapterTitle.orEmpty(), row.startOffset.toLong(),
            row.endOffset.toLong(), anchor?.quote.orEmpty(), row.note, row.colorIndex, hash(gson.toJson(row)), anchor,
        )
    }

    private fun locator(json: String?): ReadingLocator? = json?.let {
        runCatching { gson.fromJson(it, ReadingLocator::class.java) }.getOrNull()
    }

    private fun checkedInput(kind: String, note: String?, color: Int) {
        require(kind == BOOKMARK || kind == HIGHLIGHT) { "标记类型无效" }
        require(note == null || note.length <= Bookmark.MAX_NOTE_LENGTH) { "备注最多 ${Bookmark.MAX_NOTE_LENGTH} 字" }
        require(color in 0..MAX_COLOR) { "标记颜色无效" }
    }

    private fun cleanNote(note: String?) = note?.trim()?.takeIf { it.isNotEmpty() }
    private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    private fun webRevision(content: ChapterContent) =
        hash(listOf(content.revision, content.sourceKey, content.chapter.url).joinToString("\u0000"))

    private companion object {
        const val DEFAULT_QUOTE = 64L
        const val MAX_COLOR = 4
        const val BOOKMARK = "BOOKMARK"
        const val HIGHLIGHT = "HIGHLIGHT"
        const val MAX_NOTES = 500
        const val CONFLICT = "手机或其他网页已修改此标记，请刷新列表；当前草稿已保留"
    }
}
