package io.shenread.app

import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Read-only, explicitly opted-in receipt for the already completed two-device acceptance flow. */
@HiltAndroidTest
@SpecialDeviceTest
class LanPairedProgressReceiptTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Test fun recordsExistingPairedBookProgressAndPreservedSource() = runBlocking {
        val argument = InstrumentationRegistry.getArguments().getString("lanExpectedOffset")
        assumeTrue("Requires explicit -e lanExpectedOffset 9 and the existing paired fixture", argument == "9")
        val expected = requireNotNull(argument).toLong()
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, LanManagementDependencies::class.java)
        val page = deps.management().books(TITLE, 0, 0, PAGE_SIZE)
        assertEquals("Exactly one matching book must exist", 1, page.total)
        val book = page.items.single { it.name == TITLE }
        val id = BookId(book.id)
        val position = requireNotNull(deps.positions().position(id)) { "Accepted position is missing" }
        assertEquals(expected, position.offset)
        val document = requireNotNull(deps.database().localDocumentDao().get(book.id)) {
            "The transferred local TXT must already exist; this receipt never migrates or imports it"
        }
        assertEquals(document.revision, position.revision)
        // Read the validated current local text directly, without opening a reader or recording another action.
        val text = deps.positions().textRange(id, document.revision, expected, expected + READ_LENGTH)
        assertTrue("Transferred local text must remain readable at the accepted offset", text.startsWith("这是 Android"))
        val sources = deps.management().sources("", 0, PAGE_SIZE)
        val source = sources.items.single { it.url == SOURCE_URL }
        assertFalse(source.enabled)
        val raw = JSONObject(deps.management().sourceDetail(SOURCE_URL).json)
        assertEquals("keep-unknown", raw.getString("lan-acceptance-field"))
        File(context.cacheDir, "lan-paired-receipt.json").writeText(
            JSONObject()
                .put("title", book.name)
                .put("bookId", book.id)
                .put("offset", position.offset)
                .put(
                    "source",
                    JSONObject()
                        .put("url", source.url)
                        .put("enabled", source.enabled)
                        .put("lan-acceptance-field", raw.getString("lan-acceptance-field")),
                )
                .toString(),
        )
    }

    private companion object {
        const val TITLE = "局域网网页验收"
        const val SOURCE_URL = "https://lan-source-20261113.invalid"
        const val PAGE_SIZE = 100
        const val READ_LENGTH = 32L
    }
}
