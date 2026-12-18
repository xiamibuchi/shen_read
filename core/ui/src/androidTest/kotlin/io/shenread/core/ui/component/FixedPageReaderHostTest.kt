package io.shenread.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ReaderPageTurnEffect
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FixedPageReaderHostTest {
    @get:Rule val compose = createComposeRule()

    @Test fun bookEndSwipesDoNotBlockImmediateReverse() {
        var now = 0L
        val limiter = ReaderTurnLimiter { now }
        val reported = mutableListOf<Int>()
        compose.setContent {
            FixedPageReaderHost(
                2, 0, "edges", ReaderPageTurnEffect.NONE, 0, null,
                { page, _ -> reported += page },
                Modifier.fillMaxSize().testTag("reader"), turnLimiter = limiter,
            ) { index, _, callbacks ->
                LaunchedEffect(index) { callbacks.onPosition(PageViewport()) }
                Box(Modifier.fillMaxSize()) { Text("Page $index") }
            }
        }
        compose.waitUntil(10_000) { reported.contains(0) }
        compose.onNodeWithTag("reader").performTouchInput { swipeRight(startX = width * .2f, endX = width * .8f) }
        compose.waitForIdle()
        compose.onNodeWithTag("reader").performTouchInput { swipeLeft(startX = width * .8f, endX = width * .2f) }
        compose.waitForIdle()
        assertEquals(1, reported.last())
        compose.runOnIdle { now = 200 }
        compose.onNodeWithTag("reader").performTouchInput { swipeLeft(startX = width * .8f, endX = width * .2f) }
        compose.waitForIdle()
        compose.onNodeWithTag("reader").performTouchInput { swipeRight(startX = width * .2f, endX = width * .8f) }
        compose.waitForIdle()
        assertEquals(0, reported.last())
    }

    @Test fun rapidPagingIsIgnoredUntilTwoHundredMillisecondsWithoutQueuing() {
        var now = 0L
        val limiter = ReaderTurnLimiter { now }
        val reported = mutableListOf<Int>()
        compose.setContent {
            FixedPageReaderHost(
                3, 0, "rate", ReaderPageTurnEffect.SLIDE, 250, null,
                { page, _ -> reported += page },
                Modifier.fillMaxSize().testTag("reader"),
                turnLimiter = limiter,
            ) { index, _, callbacks ->
                LaunchedEffect(index) {
                    callbacks.onAspectRatio(1f)
                    callbacks.onPosition(PageViewport())
                }
                Box(Modifier.fillMaxSize()) { Text("Page $index") }
            }
        }
        compose.waitUntil(10_000) { reported.contains(0) }
        compose.onNodeWithTag("reader").performTouchInput { swipeLeft(startX = width * .8f, endX = width * .2f) }
        compose.waitForIdle()
        assertEquals(1, reported.last())
        compose.runOnIdle { now = 199 }
        compose.onNodeWithTag("reader").performTouchInput { swipeLeft(startX = width * .8f, endX = width * .2f) }
        compose.waitForIdle()
        assertEquals(1, reported.last())
        compose.runOnIdle { now = 200 }
        compose.waitForIdle()
        assertEquals(1, reported.last())
        compose.onNodeWithTag("reader").performTouchInput { swipeLeft(startX = width * .8f, endX = width * .2f) }
        compose.waitForIdle()
        assertEquals(2, reported.last())
    }

    @Test fun pausingDuringUnsettledDragCancelsTheVisualTurnAndKeepsOriginalPage() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        val reported = mutableListOf<Int>()
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                FixedPageReaderHost(
                    3,
                    0,
                    "pause",
                    ReaderPageTurnEffect.SLIDE,
                    250,
                    null,
                    { page, _ -> reported += page },
                    Modifier.fillMaxSize().testTag("reader"),
                ) { index, _, callbacks ->
                    LaunchedEffect(index) {
                        callbacks.onAspectRatio(1f)
                        callbacks.onPosition(PageViewport())
                    }
                    Box(Modifier.fillMaxSize()) { Text("Page $index") }
                }
            }
        }
        compose.waitUntil(10_000) { reported.contains(0) }
        compose.onNodeWithTag("reader").performTouchInput {
            down(centerRight)
            moveTo(center, delayMillis = 300)
        }
        compose.runOnIdle { owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        compose.onNodeWithTag("reader").performTouchInput { up() }
        compose.waitForIdle()
        assertTrue(reported.all { it == 0 })
        compose.runOnIdle { owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        compose.waitForIdle()
        assertTrue(reported.all { it == 0 })
    }

    @Test fun loadingAndFailedPagesNeverBecomeReadingProgress() {
        var ready by mutableStateOf(false)
        val reported = mutableListOf<Int>()
        compose.setContent {
            FixedPageReaderHost(
                3,
                0,
                "book",
                ReaderPageTurnEffect.SLIDE,
                250,
                null,
                { page, _ -> reported += page },
                Modifier.fillMaxSize(),
            ) { index, _, callbacks ->
                LaunchedEffect(index, ready) {
                    callbacks.onAspectRatio(0.75f)
                    if (ready && index == 0) callbacks.onPosition(PageViewport())
                }
                Box(Modifier.fillMaxSize().testTag("page-$index")) { Text("page $index") }
            }
        }
        compose.waitForIdle()
        assertTrue(reported.isEmpty())
        compose.runOnIdle { ready = true }
        compose.waitUntil(10_000) { reported.contains(0) }
        compose.onNodeWithTag("page-0").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertFalse("A failed target page must not commit", reported.contains(1))
    }

    @Test fun continuousModeScrollsBetweenMultipleActualPages() {
        val reported = mutableListOf<Int>()
        compose.setContent {
            FixedPageReaderHost(
                1000,
                0,
                "book",
                ReaderPageTurnEffect.SCROLL,
                250,
                null,
                { page, _ ->
                    reported += page
                },
                Modifier.fillMaxSize().testTag("reader"),
            ) { index, continuous, callbacks ->
                assertTrue(continuous)
                LaunchedEffect(index) {
                    callbacks.onAspectRatio(1f)
                    callbacks.onPosition(PageViewport())
                }
                Box(Modifier.fillMaxSize().background(if (index % 2 == 0) Color.Red else Color.Blue)) {
                    Text("Page $index")
                }
            }
        }
        compose.waitUntil(10_000) { reported.contains(0) }
        repeat(3) {
            compose.onNodeWithTag("reader").performTouchInput { swipeUp() }
            compose.waitForIdle()
        }
        compose.waitUntil(10_000) { reported.any { it > 0 } }
        assertFalse("Lazy host must not compose all pages", reported.contains(999))
    }

    @Test fun zoomedPageKeepsHorizontalDragForPanning() {
        val reported = mutableListOf<Int>()
        compose.setContent {
            FixedPageReaderHost(
                3,
                0,
                "book",
                ReaderPageTurnEffect.COVER,
                250,
                null,
                { page, _ -> reported += page },
                Modifier.fillMaxSize().testTag("reader"),
            ) { index, _, callbacks ->
                LaunchedEffect(index) {
                    callbacks.onAspectRatio(1f)
                    callbacks.onPosition(PageViewport(zoom = 2f))
                }
                Box(Modifier.fillMaxSize()) { Text("Page $index") }
            }
        }
        compose.waitUntil(10_000) { reported.contains(0) }
        compose.onNodeWithTag("reader").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertTrue(reported.all { it == 0 })
    }

    @Test fun coveringPageActuallyAppearsAboveSourceDuringDrag() {
        dragRevealsTargetAndCancellationKeepsOriginalProgress(ReaderPageTurnEffect.COVER)
    }

    private fun dragRevealsTargetAndCancellationKeepsOriginalProgress(effect: ReaderPageTurnEffect) {
        val reported = mutableListOf<Int>()
        compose.setContent {
            FixedPageReaderHost(
                2,
                0,
                "book",
                effect,
                250,
                null,
                { page, _ -> reported += page },
                Modifier.fillMaxSize().testTag("reader"),
            ) { index, _, callbacks ->
                LaunchedEffect(index) {
                    callbacks.onAspectRatio(1f)
                    callbacks.onPosition(PageViewport())
                }
                Box(Modifier.fillMaxSize().background(if (index == 0) Color.Red else Color.Blue))
            }
        }
        compose.waitUntil(10_000) { reported.contains(0) }
        compose.onNodeWithTag("reader").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * .85f, centerY))
            moveTo(center, delayMillis = 400)
        }
        val pixels = compose.onNodeWithTag("reader").captureToImage().toPixelMap()
        var targetPixels = 0
        for (y in 0 until pixels.height step 8) {
            for (x in 0 until pixels.width step 8) {
                val pixel = pixels[x, y]
                if (pixel.blue > 0.8f && pixel.red < 0.2f) targetPixels++
            }
        }
        assertTrue("The next page must actually be revealed under the curl", targetPixels > 20)
        assertTrue("Preview must not commit the next page", reported.all { it == 0 })
        compose.onNodeWithTag("reader").performTouchInput {
            moveTo(androidx.compose.ui.geometry.Offset(width * .85f, centerY), delayMillis = 400)
            up()
        }
        compose.waitForIdle()
        assertTrue("Cancelled drag must retain the original page", reported.all { it == 0 })
    }

    @Test fun footerNavigationBackToPreviouslyReadyPageStillReportsItsPosition() {
        var target by mutableIntStateOf(0)
        var command by mutableLongStateOf(0)
        val reported = mutableListOf<Int>()
        compose.setContent {
            FixedPageReaderHost(
                3, target, "book", ReaderPageTurnEffect.SLIDE, 250, null,
                { page, _ ->
                    reported += page
                }, Modifier.fillMaxSize(), navigationRequest = command,
            ) { index, _, callbacks ->
                LaunchedEffect(index) {
                    callbacks.onAspectRatio(1f)
                    callbacks.onPosition(PageViewport())
                }
                Box(Modifier.fillMaxSize()) { Text("Page $index") }
            }
        }
        compose.waitUntil(10_000) { reported.lastOrNull() == 0 }
        compose.runOnIdle {
            target = 1
            command++
        }
        compose.waitUntil(10_000) { reported.lastOrNull() == 1 }
        compose.runOnIdle {
            target = 0
            command++
        }
        compose.waitUntil(10_000) { reported.lastOrNull() == 0 }
    }

    @Test fun switchingBetweenPagedAndContinuousKeepsTheSettledDistantPage() {
        var selected by mutableIntStateOf(0)
        var command by mutableLongStateOf(0)
        var effect by mutableStateOf(ReaderPageTurnEffect.SLIDE)
        var viewport by mutableStateOf<PageViewport?>(null)
        val reported = mutableListOf<Int>()
        compose.setContent {
            FixedPageReaderHost(
                100, selected, "book", effect, 250, viewport,
                { page, position ->
                    selected = page
                    viewport = position
                    reported += page
                },
                Modifier.fillMaxSize(), navigationRequest = command,
            ) { index, _, callbacks ->
                LaunchedEffect(index, effect == ReaderPageTurnEffect.SCROLL) {
                    callbacks.onAspectRatio(1f)
                    callbacks.onPosition(PageViewport())
                }
                Box(Modifier.fillMaxSize()) { Text("Page $index") }
            }
        }
        compose.waitUntil(10_000) { reported.lastOrNull() == 0 }
        compose.runOnIdle {
            selected = 17
            command++
        }
        compose.waitUntil(10_000) { reported.lastOrNull() == 17 }
        compose.runOnIdle {
            reported.clear()
            effect = ReaderPageTurnEffect.SCROLL
        }
        compose.waitUntil(10_000) { reported.lastOrNull() == 17 }
        compose.runOnIdle {
            reported.clear()
            effect = ReaderPageTurnEffect.SLIDE
        }
        compose.waitUntil(10_000) { reported.lastOrNull() == 17 }
        assertFalse(reported.contains(0))
    }
}
