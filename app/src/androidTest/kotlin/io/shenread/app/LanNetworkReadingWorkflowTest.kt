package io.shenread.app

import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.WebHandoff
import io.shenread.core.contracts.repository.WebReadingRepository
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LanNetworkReadingDependencies {
    fun books(): BookRepository
    fun chapters(): ChapterRepository
    fun positions(): LocalBookRepository
    fun web(): WebReadingRepository
}

@HiltAndroidTest
class LanNetworkReadingWorkflowTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Test fun cachedNetworkTextUsesOriginalSourceCoordinatesAndRejectsIdenticalTextAfterSourceChange() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, LanNetworkReadingDependencies::class.java)
        val id = BookId("https://lan.invalid/books/${UUID.randomUUID()}")
        val book = Book(
            id, "网络阅读测试", "作者", "https://source-a.invalid", null, null, 0, 1,
            null, null, 0, sourceBookUrl = "https://source-a.invalid/book/1",
        )
        deps.books().upsert(book)
        try {
            deps.chapters().cacheChapters(id, listOf(BookChapter(id, 0, "第一章", url = "https://source-a.invalid/ch/1")))
            deps.chapters().cacheContent(id, 0, "第一段原文。\n第二段接续文字😀。\n第三段原文。")
            val web = deps.web().read(id.value, null, null)
            assertEquals("network-text", web.format)
            val offset = web.text.indexOf("第二段").toLong()
            val accepted = deps.web().handoff(id.value, WebHandoff(0, offset, web.revision, web.basePosition))
            assertEquals(offset, accepted.offsetInChapter)
            assertEquals("https://source-a.invalid/ch/1", accepted.chapterUrl)
            assertEquals(ReadingSource.key(book.origin, book.sourceBookUrl), accepted.sourceKey)
            assertEquals(accepted, deps.positions().position(id))
            val next = deps.web().read(id.value, null, null)
            assertEquals(offset, next.resumeOffset)
            deps.books().upsert(
                book.copy(origin = "https://source-b.invalid", sourceBookUrl = "https://source-b.invalid/book/1"),
            )
            var rejected = false
            try {
                deps.web().handoff(id.value, WebHandoff(0, offset + 1, next.revision, next.basePosition))
            } catch (
                _: IllegalArgumentException,
            ) {
                rejected = true
            }
            assertTrue("Identical text on a changed source must not pass the web revision guard", rejected)
            assertEquals(accepted, deps.positions().position(id))
            assertEquals(0L, deps.web().read(id.value, null, null).resumeOffset)
        } finally {
            deps.books().remove(id)
        }
    }
}
