package io.shenread.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.data.repository.BookDownloadStats
import io.shenread.core.data.repository.BookDownloadStatsRepository
import io.shenread.core.data.repository.OfflineImageFiles
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.model.source.PreparedBookImage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface DownloadStatsDependencies {
    fun books(): BookRepository
    fun chapters(): ChapterRepository
    fun stats(): BookDownloadStatsRepository
    fun offlineImageFiles(): OfflineImageFiles
}

@HiltAndroidTest
class BookDownloadStatsTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var deps: DownloadStatsDependencies
    private val id = BookId("size-test-${UUID.randomUUID()}")
    private val other = BookId("size-other-${UUID.randomUUID()}")

    @Before fun setup() {
        hilt.inject()
        deps = EntryPointAccessors.fromApplication(context, DownloadStatsDependencies::class.java)
    }

    private fun imageDir(book: BookId) = File(
        context.filesDir,
        "book-images/" + MessageDigest.getInstance("SHA-256").digest(book.value.toByteArray())
            .joinToString("") { "%02x".format(it) },
    )

    @After fun close() = runBlocking {
        for (book in listOf(id, other)) {
            deps.chapters().clearChapters(book)
            deps.books().remove(book)
            imageDir(book).deleteRecursively()
        }
    }

    @Test fun countsOnlyRealChaptersAndTheirUtf8ContentsAndCommittedImages() = runBlocking {
        for (book in listOf(id, other)) {
            deps.books().upsert(Book(book, "书", "作者", "source", null, null, 0, 3, null, null, 0))
        }
        deps.chapters().cacheChapters(
            id,
            listOf(
                BookChapter(id, 0, "卷一", isVolume = true),
                BookChapter(id, 1, "第一章"),
                BookChapter(id, 2, "第二章"),
            ),
        )
        val text = "中文正文abc"
        for ((index, content) in listOf(0 to "卷名", 1 to text, 99 to "过期正文")) {
            deps.chapters().cacheContent(id, index, content)
        }
        val request = BookImageRequest("https://fixture/image", bookId = id, isCover = false)
        val prepared = PreparedBookImage(request, null, null, request.url, emptyMap(), "key")
        deps.offlineImageFiles().write(prepared, ByteArray(2048))
        deps.offlineImageFiles().write(prepared.copy(request = request.copy(bookId = other)), ByteArray(4096))
        File(imageDir(id), "unfinished.new").writeBytes(ByteArray(100))
        assertEquals(BookDownloadStats(2, 1, text.toByteArray(Charsets.UTF_8).size + 2048L), deps.stats().snapshot(id))
        deps.chapters().clearChapters(id)
        assertEquals(BookDownloadStats(0, 0, 2048), deps.stats().snapshot(id))
    }

    @Test fun missingCatalogueHasNoInventedCountOrSize() = runBlocking {
        assertEquals(BookDownloadStats(0, 0, 0), deps.stats().snapshot(id))
    }
}
