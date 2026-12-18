@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookshelfEntryEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real DAO pagination only: these timings do not measure HTTP, browser rendering or UI latency/p95. */
@RunWith(AndroidJUnit4::class)
class LanShelfScaleTest {
    @Test fun tenThousandRowsKeepSortsPageBoundariesAndShelfFiltersConsistent() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        try {
            seed(database)
            val visible = (0 until TOTAL).filterNot { it in EXCLUDED }
            assertEquals(TOTAL - EXCLUDED.size, database.bookDao().managementCount("", 0))
            for (sort in listOf("recent", "name", "author", "updated")) {
                val expected = visible.sortedWith(
                    compareBy<Int> { if (it == PINNED) 0 else 1 }
                        .thenBy { sortValue(sort, it) },
                )
                val finalOffset = (expected.lastIndex / PAGE_SIZE) * PAGE_SIZE
                for (offset in listOf(0, PAGE_SIZE, finalOffset)) {
                    val rows = page(database, sort, offset)
                    assertEquals(
                        "$sort offset=$offset",
                        expected.drop(offset).take(PAGE_SIZE).map(::id),
                        rows.map { it.bookUrl },
                    )
                    assertTrue(rows.size <= PAGE_SIZE)
                    assertTrue(rows.none { row -> EXCLUDED.any { id(it) == row.bookUrl } })
                }
                assertTrue(page(database, sort, expected.size).isEmpty())
            }
            // Count and page apply the same case-insensitive name/author, group and membership predicates.
            val filtered = visible.filter { it < 100 && it % 4 == 2 }
            assertEquals(filtered.size, database.bookDao().managementCount("AUTHOR-099", 2))
            assertEquals(
                filtered.map(::id),
                database.bookDao()
                    .managementPage("AUTHOR-099", 2, PAGE_SIZE, 0, "name").map { it.bookUrl },
            )
            assertEquals(TOTAL / 4, database.bookDao().managementCount("", -1))
            assertEquals(0, database.bookDao().managementCount("no-such-book", 0))
            assertTrue(database.bookDao().managementPage("no-such-book", 0, PAGE_SIZE, 0).isEmpty())
        } finally {
            database.close()
        }
    }

    private suspend fun seed(database: ShenReadDatabase) = database.withTransaction {
        repeat(TOTAL) { index ->
            database.bookDao().upsertEntity(
                BookEntity(
                    bookUrl = id(index),
                    name = "book-${number(index)}",
                    author = "author-${number(TOTAL - 1 - index)}",
                    origin = "scale-test-source",
                    coverUrl = null,
                    intro = null,
                    groupId = (index % 4).toLong(),
                    totalChapterCount = 0,
                    lastReadChapterTitle = null,
                    lastReadAt = ((index * 37) % TOTAL).toLong(),
                    updatedAt = ((index * 73) % TOTAL).toLong(),
                ),
            )
        }
        database.bookshelfDao().put(BookshelfEntryEntity(id(17), archived = true))
        database.bookshelfDao().put(BookshelfEntryEntity(id(42), onShelf = false))
        database.bookshelfDao().put(BookshelfEntryEntity(id(TOTAL - 1), archived = true, onShelf = false))
        database.bookshelfDao().put(BookshelfEntryEntity(id(PINNED), pinned = true))
    }

    private suspend fun page(database: ShenReadDatabase, sort: String, offset: Int): List<BookEntity> {
        val started = SystemClock.elapsedRealtimeNanos()
        val rows = database.bookDao().managementPage("", 0, PAGE_SIZE, offset, sort)
        val elapsedMicros = (SystemClock.elapsedRealtimeNanos() - started) / 1000
        Log.i("LanShelfScaleTest", "DAO rows=$TOTAL sort=$sort offset=$offset returned=${rows.size} us=$elapsedMicros")
        return rows
    }

    private fun sortValue(sort: String, index: Int): Int = when (sort) {
        "name" -> index
        "author" -> TOTAL - 1 - index
        "updated" -> -((index * 73) % TOTAL)
        else -> -((index * 37) % TOTAL)
    }

    private fun id(index: Int) = "scale:${number(index)}"
    private fun number(index: Int) = index.toString().padStart(5, '0')

    private companion object {
        const val TOTAL = 10_000
        const val PAGE_SIZE = 30
        const val PINNED = 5000
        val EXCLUDED = setOf(17, 42, TOTAL - 1)
    }
}
