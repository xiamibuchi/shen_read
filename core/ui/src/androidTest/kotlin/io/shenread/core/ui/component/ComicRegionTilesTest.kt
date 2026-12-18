@file:Suppress("MagicNumber")

package io.shenread.core.ui.component

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.github.panpf.zoomimage.subsampling.ImageSource
import com.github.panpf.zoomimage.subsampling.fromFile
import com.github.panpf.zoomimage.util.IntRectCompat
import io.shenread.core.comic.*
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import androidx.compose.ui.graphics.Color as ComposeColor

class ComicRegionTilesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aLoadedImageReplaysReadinessWhenTheReadingSessionChanges() {
        val bitmap = Bitmap.createBitmap(256, 512, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        var generation by mutableIntStateOf(0)
        val ratios = mutableSetOf<Int>()
        val positions = mutableSetOf<Int>()
        compose.setContent {
            val current = generation
            LocalPageSurface(
                "same-image",
                "page",
                null,
                remember(current) {
                    {
                        positions.add(current)
                        Unit
                    }
                },
                Modifier.fillMaxSize(),
                imageModel = bitmap,
                onAspectRatio = remember(current) {
                    {
                        ratios.add(current)
                        Unit
                    }
                },
            )
        }
        compose.waitUntil(20_000) { 0 in ratios && 0 in positions }
        compose.runOnIdle { generation = 1 }
        compose.waitUntil(10_000) { 1 in ratios && 1 in positions }
    }

    @Test fun aPartlyVisibleHorizontalLongPageStartsAtTheTopAndPansWithinItsOwnBounds() {
        val file = longFixture()
        val portrait = Bitmap.createBitmap(320, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val settings = ComicReaderSettings(layout = ComicLayoutMode.HORIZONTAL_CONTINUOUS, smartCrop = true)
        val positions = mutableListOf<ComicProgress>()
        val windows = mutableMapOf<Int, ComicPageWindow>()
        try {
            compose.setContent {
                ComicPageReaderHost(
                    listOf(ComicPage("portrait", "portrait", 320, 800), ComicPage("strip", "strip", 256, 12_000)),
                    0,
                    null,
                    "boundary",
                    settings,
                    positions::add,
                    Modifier.fillMaxSize(),
                ) { index, _, _, callbacks ->
                    SideEffect { callbacks.continuousWindow?.let { windows[index] = it } }
                    ComicStripPageSurface(
                        if (index == 0) portrait else file.toUriString(),
                        "Page $index",
                        settings,
                        callbacks,
                        Modifier.fillMaxSize(),
                    )
                }
            }
            compose.waitUntil(20_000) { positions.lastOrNull()?.itemIndex == 0 && windows[1] != null }
            compose.runOnIdle {
                assertEquals("The next strip must show its beginning before focus changes", 0, windows[1]?.topPx)
            }
            compose.onNodeWithTag("comic-continuous-viewport").performTouchInput { swipeLeft() }
            compose.waitUntil(20_000) { positions.lastOrNull()?.itemIndex == 1 }
            val before = requireNotNull(windows[1])
            repeat(3) {
                compose.onNodeWithTag("comic-continuous-viewport").performTouchInput { swipeUp() }
                compose.waitForIdle()
            }
            compose.waitUntil(10_000) { requireNotNull(windows[1]).topPx > before.topPx }
            val moved = requireNotNull(windows[1])
            assertTrue(moved.topPx + moved.heightPx <= moved.pageHeightPx)
            assertEquals(1, positions.last().itemIndex)
            repeat(5) {
                compose.onNodeWithTag("comic-continuous-viewport").performTouchInput { swipeDown() }
                compose.waitForIdle()
            }
            compose.runOnIdle {
                assertEquals(0, windows[1]?.topPx)
                assertEquals(1, positions.last().itemIndex)
            }
        } finally {
            file.delete()
        }
    }

    @Test fun croppedLongPageRetainsNativePixelsAndRendersSharpLines() {
        val file = longFixture()
        val settings = ComicReaderSettings(layout = ComicLayoutMode.HORIZONTAL_CONTINUOUS, smartCrop = true)
        var prepared: ComicPreparedPage? = null
        try {
            compose.setContent {
                ComicImagePreparation(file.toUriString(), ComicPagePart.WHOLE, settings) { page ->
                    SideEffect { prepared = page }
                    LocalPageSurface(
                        file.toUriString(),
                        "sharp long page",
                        null,
                        {},
                        Modifier.fillMaxSize(),
                        imageModel = page,
                        contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
                        controlledViewport = PageViewport(y = .8f),
                    )
                }
            }
            compose.waitUntil(20_000) { prepared != null }
            val page = requireNotNull(prepared)
            assertEquals(12_000, page.sourceHeight)
            assertNotNull("Crop must retain an original-image tile source", page.tiles)
            runBlocking {
                val tiles = requireNotNull(page.tiles)
                val decoder = tiles.factory.create(tiles.image, tiles.source)
                decoder.prepare()
                try {
                    val tile = decoder.decodeRegion(IntRectCompat(30, 9000, 62, 9032), 1)
                    try {
                        assertEquals(32, tile.width)
                        for (y in 0 until 32) {
                            val expected = if ((page.region.top + 9000 + y) % 4 < 2) Color.BLACK else Color.WHITE
                            assertEquals("Native detail at row $y", expected, tile.getPixel(10, y))
                        }
                    } finally {
                        tile.recycle()
                    }
                } finally {
                    decoder.close()
                }
            }
            compose.waitUntil(20_000) {
                val screenshot = compose.onRoot().captureToImage().asAndroidBitmap()
                try {
                    val x = screenshot.width / 2
                    val distance = (2 * screenshot.width / page.region.width).coerceAtLeast(1)
                    (screenshot.height / 4 until screenshot.height * 3 / 4 - distance).count { y ->
                        kotlin.math.abs(
                            Color.red(screenshot.getPixel(x, y)) - Color.red(screenshot.getPixel(x, y + distance)),
                        ) >
                            180
                    } > 20
                } finally {
                    screenshot.recycle()
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun croppedTileDecoderHonoursJpegOrientation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "comic-oriented.jpg")
        val bitmap = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.RED)
        canvas.drawRect(40f, 0f, 80f, 40f, Paint().apply { color = Color.BLUE })
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        bitmap.recycle()
        try {
            ExifInterface(file.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, "6")
                saveAttributes()
            }
            ComicRegionReader(ImageSource.fromFile(file.path)).use { reader ->
                assertEquals(40, reader.width)
                assertEquals(80, reader.height)
                val tile = reader.decode(android.graphics.Rect(10, 50, 30, 70), 1)
                try {
                    assertTrue(Color.blue(tile.getPixel(10, 10)) > 200)
                    assertTrue(Color.red(tile.getPixel(10, 10)) < 50)
                } finally {
                    tile.recycle()
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun quickImageSettingsApplyWithoutOpeningTheFullSettingsPage() {
        var settings by mutableStateOf(ReaderSettings())
        compose.setContent {
            androidx.compose.foundation.layout.Column { ComicImageQuickControls(settings) { settings = it } }
        }
        compose.onNodeWithText("拆成两页").performClick()
        compose.onNodeWithText("裁切白边").performClick()
        compose.onNodeWithText("画质增强").performClick()
        compose.onNodeWithText("背景跟随").performClick()
        compose.runOnIdle {
            assertEquals(io.shenread.core.model.settings.ComicSpreadMode.SPLIT, settings.comicSpreadMode)
            assertTrue(settings.comicCropBorders)
            assertTrue(settings.comicEnhance)
            assertEquals(io.shenread.core.model.settings.ComicBackgroundMode.FOLLOW_PAGE, settings.comicBackgroundMode)
        }
    }

    private fun longFixture(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "comic-sharp-strip.png")
        val bitmap = Bitmap.createBitmap(256, 12_000, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.BLACK }
        for (y in 16 until 11_984 step 4) canvas.drawRect(16f, y.toFloat(), 240f, y + 2f, paint)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }

    private fun File.toUriString() = android.net.Uri.fromFile(this).toString()
}
