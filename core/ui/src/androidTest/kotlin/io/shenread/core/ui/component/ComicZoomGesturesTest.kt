@file:Suppress("MagicNumber")

package io.shenread.core.ui.component

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.shenread.core.comic.*
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.isContinuous
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ComicZoomGesturesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun liftingOneFingerAfterPinchingContinuesToPanTheSameImage() {
        val image = fixture()
        val reported = mutableListOf<ComicProgress>()
        compose.setContent {
            Host(
                image,
                ComicReaderSettings(layout = ComicLayoutMode.HORIZONTAL_CONTINUOUS),
                reported,
                mutableMapOf(),
                initial = ComicProgress(0, 0, viewport = PageViewport(zoom = 2f)),
            )
        }
        compose.waitUntil(15_000) { reported.lastOrNull()?.viewport?.zoom == 2f }
        val host = compose.onNodeWithTag("comic-continuous-viewport")
        host.performTouchInput {
            down(0, center - Offset(60f, 0f))
            down(1, center + Offset(60f, 0f))
            repeat(4) { step ->
                val distance = 60f + (step + 1) * 7.5f
                updatePointerTo(0, center - Offset(distance, 0f))
                updatePointerTo(1, center + Offset(distance, 0f))
                move(16)
            }
            up(0)
            repeat(6) { moveBy(1, Offset(-30f, -30f), 16) }
            up(1)
        }
        compose.waitUntil(10_000) {
            reported.lastOrNull()?.viewport?.let { it.zoom > 2.9f && it.x > .525f && it.y > .515f } == true
        }
        assertEquals(0, reported.last().itemIndex)
    }

    @Test fun continuousPinchKeepsTheSourceUnderTheFingersInBothAxesAndMangaDirection() {
        val image = fixture()
        var settings by mutableStateOf(ComicReaderSettings(layout = ComicLayoutMode.HORIZONTAL_CONTINUOUS))
        val reported = mutableListOf<ComicProgress>()
        var window: ComicPageWindow? = null
        compose.setContent { Host(image, settings, reported, mutableMapOf(), { window = it }) }
        val modes = listOf(
            ComicLayoutMode.HORIZONTAL_CONTINUOUS to ComicReadingDirection.LEFT_TO_RIGHT,
            ComicLayoutMode.HORIZONTAL_CONTINUOUS to ComicReadingDirection.RIGHT_TO_LEFT,
            ComicLayoutMode.CONTINUOUS_PAGES to ComicReadingDirection.LEFT_TO_RIGHT,
        )
        for ((mode, direction) in modes) {
            compose.runOnIdle {
                settings = settings.copy(layout = mode, direction = direction)
                window = null
                reported.clear()
                reset++
            }
            compose.waitUntil(15_000) { window != null && reported.isNotEmpty() }
            val host = compose.onNodeWithTag("comic-continuous-viewport")
            val bounds = host.fetchSemanticsNode().boundsInRoot
            // Stay away from clamped edges: at an edge keeping the page in view takes precedence.
            val focus = Offset(bounds.width * .6f, bounds.height * .3f)
            val original = requireNotNull(window).viewportAt(focus.x, focus.y)
            host.performTouchInput {
                pinch(
                    start0 = focus - Offset(70f, 0f),
                    end0 = focus - Offset(140f, 0f),
                    start1 = focus + Offset(70f, 0f),
                    end1 = focus + Offset(140f, 0f),
                )
            }
            compose.waitForIdle()
            compose.waitUntil(10_000) { (reported.lastOrNull()?.viewport?.zoom ?: 0f) > 1.9f }
            val after = requireNotNull(window).viewportAt(focus.x, focus.y)
            assertEquals("Pinch X anchor in $mode/$direction", original.x, after.x, .015f)
            assertEquals("Pinch Y anchor in $mode/$direction", original.y, after.y, .015f)
        }
    }

    @Test fun longPagedImagesFitWidthPanVerticallyAndUseTheSameDoubleTapScale() {
        val bitmap = Bitmap.createBitmap(300, 12_000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        var settings by mutableStateOf(ComicReaderSettings(layout = ComicLayoutMode.HORIZONTAL_PAGED))
        val reported = mutableListOf<ComicProgress>()
        val pages = listOf(ComicPage("long", "long", 300, 12_000), ComicPage("next", "next", 300, 12_000))
        compose.setContent {
            ComicPageReaderHost(pages, 0, null, reset, settings, reported::add, Modifier.fillMaxSize()) {
                    index,
                    _,
                    _,
                    events,
                ->
                LocalPageSurface(
                    "long-$index", "long page", events.initialViewport, events.onPosition, Modifier.fillMaxSize(),
                    imageModel = bitmap, comicGestures = true, onTap = {},
                    onZoomChanged = events.onZoom, onPanLockChanged = events.onPanLock,
                    onAspectRatio = {
                        events.onSourceAspectRatio?.invoke(it)
                        events.onAspectRatio(it)
                    },
                )
            }
        }
        for (mode in listOf(ComicLayoutMode.HORIZONTAL_PAGED, ComicLayoutMode.VERTICAL_PAGED)) {
            compose.runOnIdle { settings = settings.copy(layout = mode) }
            compose.waitUntil(15_000) { reported.lastOrNull()?.itemIndex == 0 }
            val before = requireNotNull(reported.last().viewport)
            assertTrue("Long pages open at the top", before.y < .1f)
            val page = compose.onNodeWithTag("comic-page-0-WHOLE")
            page.performTouchInput { swipeUp(height * .8f, height * .2f) }
            compose.waitUntil(10_000) { (reported.lastOrNull()?.viewport?.y ?: 0f) > before.y + .005f }
            assertEquals(0, reported.last().itemIndex)
            assertEquals(1f, reported.last().viewport?.zoom)
            page.performTouchInput { doubleClick(center) }
            compose.waitUntil(10_000) { (reported.lastOrNull()?.viewport?.zoom ?: 0f) > 2.4f }
            assertEquals(2.5f, requireNotNull(reported.last().viewport).zoom, .01f)
            page.performTouchInput { doubleClick(center) }
            compose.waitUntil(10_000) { reported.lastOrNull()?.viewport?.zoom == 1f }
            compose.runOnIdle {
                reported.clear()
                reset++
            }
            compose.waitUntil(15_000) { (reported.lastOrNull()?.viewport?.y ?: 1f) < .1f }
        }
    }

    @Test fun aCroppedMangaHalfKeepsItsSourceAndZoomWhileDraggingAndRestoring() {
        val bitmap = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val reported = mutableListOf<ComicProgress>()
        val settings = ComicReaderSettings(
            direction = ComicReadingDirection.RIGHT_TO_LEFT,
            spreadMode = io.shenread.core.model.settings.ComicSpreadMode.SPLIT,
            smartCrop = true,
        )
        compose.setContent {
            ComicPageReaderHost(
                listOf(ComicPage("spread", "spread", 1200, 900)),
                0,
                null,
                "split",
                settings,
                reported::add,
                Modifier.fillMaxSize(),
            ) { _, page, _, events ->
                ComicImagePreparation(bitmap, page.part, settings) { prepared ->
                    val callbacks = remember(prepared, events) { prepared.croppedCallbacks(page.part, events) }
                    LaunchedEffect(callbacks) {
                        events.onSourceAspectRatio?.invoke(1200f / 900f)
                        events.onAspectRatio(prepared.region.width.toFloat() / prepared.region.height)
                    }
                    LocalPageSurface(
                        "split", "half", callbacks.initialViewport, callbacks.onPosition, Modifier.fillMaxSize(),
                        imageModel = prepared, comicGestures = true, onTap = {},
                        onZoomChanged = callbacks.onZoom, onPanLockChanged = callbacks.onPanLock,
                    )
                }
            }
        }
        compose.waitUntil(15_000) { reported.lastOrNull()?.viewport?.comicPart == ComicPagePart.RIGHT }
        val right = compose.onNodeWithTag("comic-page-0-RIGHT")
        right.performTouchInput { doubleClick(center) }
        compose.waitUntil(10_000) { (reported.lastOrNull()?.viewport?.zoom ?: 0f) > 2.4f }
        repeat(3) { right.performTouchInput { swipeRight(width * .2f, width * .8f) } }
        compose.waitForIdle()
        assertEquals(ComicPagePart.RIGHT, reported.last().viewport?.comicPart)
        assertTrue(requireNotNull(reported.last().viewport).x >= .5f)
        right.performTouchInput { doubleClick(center) }
        compose.waitUntil(10_000) { reported.lastOrNull()?.viewport?.zoom == 1f }
        right.performTouchInput { swipeRight(width * .2f, width * .8f) }
        compose.waitUntil(10_000) { reported.lastOrNull()?.viewport?.comicPart == ComicPagePart.LEFT }
    }

    @Test fun bothPagedAxesDoubleTapZoomPanAtTheEdgesAndOnlyTurnAfterReset() {
        val bitmap = fixture()
        var settings by mutableStateOf(ComicReaderSettings(layout = ComicLayoutMode.HORIZONTAL_PAGED))
        val reported = mutableListOf<ComicProgress>()
        val zooms = mutableMapOf<Int, Float>()
        compose.setContent { Host(bitmap, settings, reported, zooms) }
        for (mode in listOf(ComicLayoutMode.HORIZONTAL_PAGED, ComicLayoutMode.VERTICAL_PAGED)) {
            compose.runOnIdle { settings = settings.copy(layout = mode) }
            compose.waitUntil(15_000) { reported.lastOrNull()?.itemIndex == 0 }
            val page = compose.onNodeWithTag("comic-page-0-WHOLE")
            page.performTouchInput { doubleClick(Offset(width * .7f, height * .55f)) }
            compose.waitUntil(10_000) { kotlin.math.abs((zooms[0] ?: 0f) - 2.5f) < .02f }
            repeat(4) {
                page.performTouchInput {
                    if (mode == ComicLayoutMode.HORIZONTAL_PAGED) swipeLeft(width * .8f, width * .2f) else swipeUp()
                }
            }
            compose.waitForIdle()
            assertEquals("A magnified edge must never turn the page", 0, reported.last().itemIndex)
            page.assertIsDisplayed()
            page.performTouchInput { doubleClick(center) }
            compose.waitUntil(10_000) { (zooms[0] ?: 0f) <= 1.01f }
            page.performTouchInput {
                if (mode == ComicLayoutMode.HORIZONTAL_PAGED) swipeLeft(width * .8f, width * .2f) else swipeUp()
            }
            compose.waitForIdle()
            compose.waitUntil(10_000) { reported.lastOrNull()?.itemIndex == 1 }
            compose.runOnIdle {
                reported.clear()
                reset++
            }
            compose.waitUntil(10_000) { reported.lastOrNull()?.itemIndex == 0 }
        }
    }

    @Test fun bothContinuousAxesKeepTwoDimensionalPanOnTheZoomedPageAndResetToScroll() {
        val bitmap = fixture()
        var settings by mutableStateOf(ComicReaderSettings(layout = ComicLayoutMode.HORIZONTAL_CONTINUOUS))
        val reported = mutableListOf<ComicProgress>()
        compose.setContent { Host(bitmap, settings, reported, mutableMapOf()) }
        for (mode in listOf(ComicLayoutMode.HORIZONTAL_CONTINUOUS, ComicLayoutMode.CONTINUOUS_PAGES)) {
            compose.runOnIdle { settings = settings.copy(layout = mode) }
            compose.waitUntil(15_000) { reported.lastOrNull()?.itemIndex == 0 }
            val host = compose.onNodeWithTag("comic-continuous-viewport")
            host.performTouchInput { doubleClick(Offset(width * .55f, height * .4f)) }
            compose.waitUntil(10_000) { (reported.lastOrNull()?.viewport?.zoom ?: 0f) > 2.4f }
            repeat(5) { host.performTouchInput { swipeLeft() } }
            repeat(5) { host.performTouchInput { swipeUp() } }
            compose.waitForIdle()
            assertEquals("Zoomed panning stays on the same source", 0, reported.last().itemIndex)
            val end = requireNotNull(reported.last().viewport)
            assertTrue(end.x in 0f..1f && end.y in 0f..1f)
            host.performTouchInput { doubleClick(center) }
            compose.waitUntil(10_000) { reported.lastOrNull()?.viewport?.zoom == 1f }
            repeat(2) {
                host.performTouchInput { if (mode == ComicLayoutMode.HORIZONTAL_CONTINUOUS) swipeLeft() else swipeUp() }
            }
            compose.waitUntil(10_000) { (reported.lastOrNull()?.itemIndex ?: 0) > 0 }
            // Explicit return uses a new chapter identity, as directory jumps do.
            compose.runOnIdle {
                reported.clear()
                reset++
            }
            compose.waitUntil(15_000) { reported.lastOrNull()?.itemIndex == 0 }
        }
    }

    @Test fun pagedPinchKeepsTheOffCentreSourcePointAndClampsToFourTimes() {
        val bitmap = fixture()
        var position: PageViewport? = null
        var scale = 1f
        compose.setContent {
            LocalPageSurface(
                "pinch",
                "page",
                null,
                { position = it },
                Modifier.fillMaxSize(),
                imageModel = bitmap,
                comicGestures = true,
                onZoomChanged = { scale = it },
            )
        }
        compose.waitUntil(15_000) { position != null }
        val host = compose.onRoot()
        host.performTouchInput {
            val focus = Offset(width * .65f, height * .55f)
            pinch(
                start0 = focus - Offset(70f, 0f),
                end0 = focus - Offset(210f, 0f),
                start1 = focus + Offset(70f, 0f),
                end1 = focus + Offset(210f, 0f),
            )
        }
        compose.waitUntil(10_000) { (position?.zoom ?: 0f) > 2f }
        val viewport = requireNotNull(position)
        val bounds = host.fetchSemanticsNode().boundsInRoot
        val ratio = bounds.height / bounds.width
        val fitHeight = 1.5f
        val visiblePointX = viewport.x + (.65f - .5f) / viewport.zoom
        val visiblePointY = viewport.y + (.55f - .5f) * ratio / fitHeight / viewport.zoom
        assertEquals(.65f, visiblePointX, .035f)
        assertEquals(.5f + .05f * ratio / fitHeight, visiblePointY, .035f)
        host.performTouchInput {
            pinch(
                start0 = center - Offset(35f, 0f),
                end0 = center - Offset(width * .4f, 0f),
                start1 = center + Offset(35f, 0f),
                end1 = center + Offset(width * .4f, 0f),
            )
        }
        compose.waitUntil(10_000) { scale >= 3.95f }
        assertTrue(scale <= 4.01f)
        host.performTouchInput { doubleClick(center) }
        compose.waitUntil(10_000) { scale <= 1.01f }
    }

    private var reset by mutableIntStateOf(0)

    @Composable private fun Host(
        image: Bitmap,
        settings: ComicReaderSettings,
        reported: MutableList<ComicProgress>,
        zooms: MutableMap<Int, Float>,
        window: (ComicPageWindow) -> Unit = {},
        initial: ComicProgress? = null,
    ) {
        ComicPageReaderHost(
            List(3) { ComicPage("$it", "$it", 600, 900) },
            0,
            initial,
            reset,
            settings,
            reported::add,
            Modifier.fillMaxSize(),
        ) { index, _, _, callbacks ->
            if (index == 0) SideEffect { callbacks.continuousWindow?.let(window) }
            if (settings.layout.isContinuous) {
                ComicStripPageSurface(image, "Page $index", settings, callbacks, Modifier.fillMaxSize())
            } else {
                LocalPageSurface(
                    "page-$index", "Page $index", callbacks.initialViewport, callbacks.onPosition,
                    Modifier.fillMaxSize(), imageModel = image, comicGestures = true, onTap = {},
                    onPanLockChanged = callbacks.onPanLock,
                    onAspectRatio = {
                        callbacks.onSourceAspectRatio?.invoke(it)
                        callbacks.onAspectRatio(it)
                    },
                    onZoomChanged = {
                        callbacks.onZoom(it)
                        zooms[index] = it
                    },
                )
            }
        }
    }

    private fun fixture(): Bitmap = Bitmap.createBitmap(600, 900, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.WHITE)
        val canvas = Canvas(this)
        val paint = Paint().apply { color = Color.BLUE }
        for (x in 30 until 600 step 60) {
            for (y in 30 until 900 step 60) {
                canvas.drawRect(x.toFloat(), y.toFloat(), x + 15f, y + 15f, paint)
            }
        }
    }
}
