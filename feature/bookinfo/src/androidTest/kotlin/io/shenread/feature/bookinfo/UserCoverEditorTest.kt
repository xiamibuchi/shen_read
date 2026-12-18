package io.shenread.feature.bookinfo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.data.repository.BookCoverRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class UserCoverEditorTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
    private val repository = BookCoverRepository(context, database.bookDao(), Dispatchers.IO)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val id = BookId("cover-editor-" + UUID.randomUUID())
    private val book = Book(id, "封面验收", "作者", "loc_book:pdf", null, null, 0, 1, null, null, 0)
    private val controller = BookCoverController(scope, id) { repository }
    private val file = File(context.cacheDir, UUID.randomUUID().toString() + ".png")

    @After fun close(): Unit = runBlocking {
        scope.cancel()
        controller.state.value.preview?.let { repository.discard(it.token) }
        database.bookDao().deleteByUrl(id.value)
        repository.removeOrphans()
        database.close()
        file.delete()
    }

    @Test fun cancellingTheVisibleCropEditorPreservesTheOriginalCover() = runBlocking {
        show()
        select()
        compose.onNodeWithText("预览与裁剪封面").assertIsDisplayed()
        compose.onNodeWithText("缩放").assertExists()
        compose.onNodeWithText("水平位置").assertExists()
        compose.onNodeWithText("垂直位置").assertExists()
        val preview = controller.state.value.preview!!
        compose.onNodeWithText("取消").performClick()
        compose.waitUntil(10_000) { controller.state.value.preview == null && !File(preview.path).exists() }
        assertNull(repository.asset(id))
    }

    @Test fun saveCommitsOnlyAfterConfirmationAndResetKeepsBookIdentity() = runBlocking {
        show()
        select()
        assertNull(repository.asset(id))
        compose.onNodeWithTag("cover-save").performClick()
        compose.waitUntil(10_000) { controller.state.value.preview == null && !controller.state.value.busy }
        assertNotNull(repository.asset(id))
        InstrumentationRegistry.getInstrumentation().runOnMainSync { controller.reset() }
        compose.waitUntil(10_000) { !controller.state.value.busy }
        assertNull(repository.asset(id))
        assertEquals(id.value, database.bookDao().getByUrl(id.value)!!.bookUrl)
        assertEquals("https://publisher-cover", database.bookDao().getByUrl(id.value)!!.coverUrl)
    }

    private suspend fun show() {
        database.bookDao().upsert(
            BookEntity(
                id.value,
                book.name,
                book.author,
                book.origin,
                "https://publisher-cover",
                null,
                0,
                1,
                null,
                null,
                0,
            ),
        )
        val bitmap = Bitmap.createBitmap(360, 600, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GREEN)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        compose.setContent { MaterialTheme { BookCoverActions(book, controller) } }
    }

    private fun select() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { controller.select(Uri.fromFile(file).toString()) }
        compose.waitUntil(10_000) { controller.state.value.preview != null && !controller.state.value.busy }
    }
}
