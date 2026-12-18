package io.shenread.core.data.localbook

import com.google.gson.Gson
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ReadingPositionEntity
import io.shenread.core.model.book.ReadingLocator

/** Caller holds the book transaction. Only anchors belonging to the edited version move. */
internal class CorrectionAnchors(private val database: ShenReadDatabase) {
    private val gson = Gson()

    suspend fun move(id: String, revision: String, transform: (ReadingLocator) -> ReadingLocator) {
        fun mapped(json: String?): ReadingLocator? = json?.let {
            gson.fromJson(it, ReadingLocator::class.java).takeIf { anchor ->
                anchor.revision == revision
            }?.let(transform)
        }
        for (mark in database.bookmarkDao().getByBook(id)) {
            val next = mapped(mark.locatorJson) ?: continue
            database.bookmarkDao().insert(
                mark.copy(
                    chapterIndex = next.chapterIndex,
                    chapterTitle = next.chapterTitle ?: mark.chapterTitle,
                    charOffset = (next.offsetInChapter ?: 0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    locatorJson = gson.toJson(next),
                ),
            )
        }
        for (mark in database.highlightDao().getByBook(id)) {
            val next = mapped(mark.locatorJson) ?: continue
            val start = (next.offsetInChapter ?: 0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val length = ((next.endOffset ?: next.offset) - next.offset).coerceAtLeast(0)
            database.highlightDao().upsert(
                mark.copy(
                    chapterIndex = next.chapterIndex,
                    startOffset = start,
                    endOffset = (start + length).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    locatorJson = gson.toJson(next),
                ),
            )
        }
        mapped(database.localDocumentDao().position(id)?.locatorJson)?.let {
            database.localDocumentDao().savePosition(ReadingPositionEntity(id, gson.toJson(it)))
        }
    }
}
