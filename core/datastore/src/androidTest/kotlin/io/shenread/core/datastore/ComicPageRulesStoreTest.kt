package io.shenread.core.datastore

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.book.BookId
import io.shenread.core.model.comic.ComicPageRule
import io.shenread.core.model.settings.ComicSpreadMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ComicPageRulesStoreTest {
    @Test fun bookAndPageChoicesSurviveReopeningAndStayIsolated() = runBlocking {
        val file =
            File(
                InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
                "${UUID.randomUUID()}.preferences_pb",
            )
        val book = BookId("comic-one")
        val id = "a".repeat(64)
        var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        fun store() = ComicPageRulesStore(PreferenceDataStoreFactory.create(scope = scope) { file })
        try {
            var rules = store()
            rules.setDefault(book, ComicSpreadMode.SPLIT)
            rules.setPage(book, id, ComicPageRule.KEEP)
            assertTrue(rules.observe(BookId("comic-two")).first().pages.isEmpty())
            scope.coroutineContext[Job]!!.cancelAndJoin()
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            rules = store()
            assertEquals(ComicSpreadMode.SPLIT, rules.observe(book).first().defaultMode)
            assertEquals(ComicPageRule.KEEP, rules.observe(book).first().pages[id])
            rules.setDefault(book, null)
            assertEquals(ComicPageRule.KEEP, rules.observe(book).first().pages[id])
            rules.setPage(book, id, ComicPageRule.FOLLOW_BOOK)
            assertTrue(rules.observe(book).first().pages.isEmpty())
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            file.delete()
        }
    }

    @Test fun corruptAndFutureValuesFallBackWithoutForcingASplit() {
        assertNull(ComicPageRulesStore.decode("not-json").defaultMode)
        val rules = ComicPageRulesStore.decode("""{"default":"FUTURE","pages":{"id":"UNKNOWN"}}""")
        assertNull(rules.defaultMode)
        assertTrue(rules.pages.isEmpty())
    }
}
