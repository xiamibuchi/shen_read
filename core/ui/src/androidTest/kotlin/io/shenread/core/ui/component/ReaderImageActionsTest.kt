package io.shenread.core.ui.component

import android.provider.MediaStore
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.book.ReaderImageInfo
import io.shenread.core.model.settings.ReaderPageTurnEffect
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

class ReaderImageActionsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun localImageDragsTurnPagesAndViewerDoesNotChangeReadingPosition() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(context.cacheDir, "image-pages-" + UUID.randomUUID() + ".png")
        writeLargePng(source)
        val positions = mutableListOf<Int>()
        try {
            compose.setContent {
                FixedPageReaderHost(
                    2,
                    0,
                    "images",
                    ReaderPageTurnEffect.NONE,
                    0,
                    null,
                    { page, _ -> positions += page },
                    Modifier.fillMaxSize().testTag("image-pages"),
                ) { index, _, callbacks ->
                    LocalPageSurface(
                        source.toURI().toString(),
                        "图片 $index",
                        null,
                        callbacks.onPosition,
                        Modifier.fillMaxSize(),
                        onAspectRatio = callbacks.onAspectRatio,
                    )
                }
            }
            compose.waitUntil(15_000) { positions.contains(0) }
            compose.onNodeWithTag("image-pages").performTouchInput {
                swipeLeft(startX = width * .8f, endX = width * .2f)
            }
            compose.waitUntil(10_000) { positions.lastOrNull() == 1 }
            compose.onNodeWithContentDescription("图片 1").performTouchInput { click() }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("reader-image-ready").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("reader-image-zoom").performTouchInput { doubleClick() }
            compose.onNodeWithTag("reader-image-toolbar").assertIsDisplayed()
            compose.onNodeWithTag("reader-image-zoom").performTouchInput { swipeLeft() }
            compose.runOnIdle { assertEquals(1, positions.last()) }
            val imageBounds = compose.onNodeWithTag("reader-image-zoom").fetchSemanticsNode().boundsInRoot
            compose.onNodeWithTag("reader-image-zoom").performTouchInput { click() }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("reader-image-toolbar").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithTag("reader-image-viewer").assertExists()
            assertEquals(imageBounds, compose.onNodeWithTag("reader-image-zoom").fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithTag("reader-image-zoom").performTouchInput { doubleClick() }
            compose.onNodeWithTag("reader-image-toolbar").assertDoesNotExist()
            compose.onNodeWithTag("reader-image-zoom").performTouchInput { click() }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("reader-image-close").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("reader-image-close").performClick()
            compose.onNodeWithTag("reader-image-viewer").assertDoesNotExist()
            compose.onNodeWithContentDescription("图片 1").assertIsDisplayed()
            compose.runOnIdle { assertEquals(1, positions.last()) }
        } finally {
            source.delete()
        }
    }

    @Test fun viewerSavesOriginalBytesAndDeletesItsTemporaryCopyAfterClose() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "image-viewer-test-" + UUID.randomUUID() + ".png"
        val source = File(context.cacheDir, name)
        writeLargePng(source)
        val original = source.readBytes()
        var temporary: File? = null
        var shown by mutableStateOf(true)
        var saved: android.net.Uri? = null
        try {
            compose.setContent {
                if (shown) {
                    ReaderImageActions(name, "验收插图", { target ->
                        temporary = target
                        source.inputStream().use { input -> target.outputStream().use { copyReaderImage(input, it) } }
                        ReaderImageInfo(name, "image/png")
                    }) { shown = false }
                }
            }
            compose.onNodeWithTag("reader-image-viewer").assertExists()
            compose.onNodeWithTag("reader-image-menu").assertDoesNotExist()
            compose.onNodeWithTag("reader-image-save").assertDoesNotExist()
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("reader-image-ready").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("reader-image-zoom").performTouchInput { doubleClick() }
            compose.onNodeWithTag("reader-image-viewer").assertExists()
            compose.onNodeWithTag("reader-image-zoom").performTouchInput { swipeLeft() }
            compose.onNodeWithTag("reader-image-zoom").performTouchInput { doubleClick() }
            compose.onNodeWithTag("reader-image-viewer").assertExists()
            compose.onNodeWithTag("reader-image-zoom").performTouchInput { longClick() }
            compose.onNodeWithTag("reader-image-menu").assertExists()
            compose.onNodeWithTag("reader-image-share").assertExists()
            compose.onNodeWithTag("reader-image-save").performClick()
            compose.waitUntil(10_000) {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Images.Media.IS_PENDING),
                    MediaStore.Images.Media.DISPLAY_NAME + "=?",
                    arrayOf(name),
                    null,
                )!!.use { it.moveToFirst() && it.getInt(0) == 0 }
            }
            compose.onNodeWithTag("reader-image-status").assertDoesNotExist()
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.IS_PENDING),
                MediaStore.Images.Media.DISPLAY_NAME + "=?",
                arrayOf(name),
                null,
            )!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                saved =
                    android.content.ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        cursor.getLong(0),
                    )
                assertEquals(0, cursor.getInt(1))
            }
            context.contentResolver.openInputStream(saved!!)!!.use { assertArrayEquals(original, it.readBytes()) }
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("reader-image-menu").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithTag("reader-image-menu").assertDoesNotExist()
            compose.onNodeWithTag("reader-image-viewer").assertExists()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.waitUntil(10_000) { temporary?.exists() == false }
            compose.onNodeWithTag("reader-image-viewer").assertDoesNotExist()
        } finally {
            saved?.let { context.contentResolver.delete(it, null, null) }
            source.delete()
        }
    }

    /** 60 MP / 229 MiB ARGB when fully decoded; generate one scanline at a time. */
    private fun writeLargePng(file: File) {
        val width = 6000
        val height = 10000
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { output ->
            val row = ByteArray(1 + width * 4)
            repeat(width) { x ->
                row[1 + x * 4] = (x % 256).toByte()
                row[2 + x * 4] = 100
                row[3 + x * 4] = 80
                row[4 + x * 4] = 255.toByte()
            }
            repeat(height) { y ->
                row[2] = (y % 256).toByte()
                output.write(row)
            }
        }
        DataOutputStream(file.outputStream()).use { output ->
            output.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
            fun chunk(type: String, bytes: ByteArray) {
                val typeBytes = type.toByteArray(Charsets.US_ASCII)
                output.writeInt(bytes.size)
                output.write(typeBytes)
                output.write(bytes)
                output.writeInt(
                    CRC32().apply {
                        update(typeBytes)
                        update(bytes)
                    }.value.toInt(),
                )
            }
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use {
                it.writeInt(width)
                it.writeInt(height)
                it.write(byteArrayOf(8, 6, 0, 0, 0))
            }
            chunk("IHDR", header.toByteArray())
            chunk("IDAT", compressed.toByteArray())
            chunk("IEND", byteArrayOf())
        }
    }
}
