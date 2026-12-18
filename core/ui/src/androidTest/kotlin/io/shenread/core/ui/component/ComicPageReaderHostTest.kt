package io.shenread.core.ui.component

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import io.shenread.core.comic.*
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ComicPageMode
import io.shenread.core.model.settings.ComicSpreadMode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ComicPageReaderHostTest {
    @get:Rule val compose = createComposeRule()

    @Test fun captureKeepsTheVisiblePositionDuringContinuousDragsInBothAxes() {
        val capture = ReadingPositionCapture()
        val reported = mutableListOf<ComicProgress>()
        var layout by mutableStateOf(ComicLayoutMode.HORIZONTAL_CONTINUOUS)
        var open by mutableStateOf(0)
        compose.setContent {
            CompositionLocalProvider(LocalReadingPositionCapture provides capture) {
                key(open) { Host(ComicReaderSettings(layout = layout), reported) }
            }
        }
        for (axis in listOf(ComicLayoutMode.HORIZONTAL_CONTINUOUS, ComicLayoutMode.CONTINUOUS_PAGES)) {
            compose.runOnIdle {
                layout = axis
                open++
                reported.clear()
            }
            compose.waitUntil(10_000) { reported.lastOrNull()?.itemIndex == 0 }
            val view = compose.onNodeWithTag("comic-continuous-viewport")
            val before = compose.runOnIdle { reported.last() }
            view.performTouchInput {
                down(center)
                val movement = if (axis == ComicLayoutMode.HORIZONTAL_CONTINUOUS) {
                    Offset(-width * .35f, 0f)
                } else {
                    Offset(0f, -height * .35f)
                }
                repeat(4) { moveBy(movement / 4f) }
            }
            val captured = compose.runOnIdle {
                capture.capture()
                reported.last()
            }
            assertNotEquals(before, captured)
            view.performTouchInput { up() }
        }
    }

    @Test fun horizontalContinuousMangaStartsAtTheFirstPageAndSwipesForward() {
        val reported = mutableListOf<ComicProgress>()
        compose.setContent {
            Host(
                ComicReaderSettings(
                    layout = ComicLayoutMode.HORIZONTAL_CONTINUOUS,
                    direction = ComicReadingDirection.RIGHT_TO_LEFT,
                ),
                reported,
            )
        }
        compose.waitUntil(10_000) { reported.lastOrNull()?.itemIndex == 0 }
        repeat(2) {
            compose.onNodeWithTag("comic-continuous-viewport").performTouchInput {
                swipeRight(startX = width * .2f, endX = width * .8f)
            }
            compose.waitForIdle()
        }
        compose.waitUntil(10_000) { (reported.lastOrNull()?.itemIndex ?: 0) > 0 }
    }

    @Test fun horizontalTallPageCanPanVerticallyWithoutChangingTheSourcePage() {
        val reported = mutableListOf<ComicProgress>()
        compose.setContent {
            Host(ComicReaderSettings(layout = ComicLayoutMode.HORIZONTAL_CONTINUOUS), reported, tall = 0)
        }
        compose.waitUntil(10_000) { reported.isNotEmpty() }
        val initial = requireNotNull(reported.last().viewport)
        assertTrue(initial.y < .1f)
        compose.onNodeWithTag("comic-continuous-viewport").performTouchInput {
            swipeUp(startY = height * .8f, endY = height * .2f)
        }
        compose.waitUntil(10_000) { (reported.lastOrNull()?.viewport?.y ?: 0f) > initial.y + .001f }
        assertEquals(0, reported.last().itemIndex)
        assertEquals(1f, reported.last().viewport?.zoom)
    }

    @Test fun continuousIsOneLayoutAndWebtoonIsOnlyAGapPreset() {
        var settings by mutableStateOf(io.shenread.core.model.settings.ReaderSettings())
        compose.setContent { ComicReadingSettingsForm(settings) { settings = it } }
        compose.onNodeWithText("连续滚动").performClick()
        compose.runOnIdle { assertEquals(ComicLayoutMode.HORIZONTAL_CONTINUOUS, settings.comicLayout) }
        compose.onNodeWithText("纵向").performClick()
        val orderTip = compose.onNodeWithText("纵向阅读沿用原页序。")
        compose.onNodeWithText("左→右").performClick()
        orderTip.assertDoesNotExist()
        compose.onNodeWithText("右→左").performClick()
        orderTip.assertExists()
        val increaseGap = compose.onNodeWithTag("comic-page-gap-larger")
        val decreaseGap = compose.onNodeWithTag("comic-page-gap-smaller")
        increaseGap.performClick()
        increaseGap.performClick()
        compose.runOnIdle { assertEquals(16, settings.comicPageSpacingDp) }
        decreaseGap.performClick()
        decreaseGap.performClick()
        compose.runOnIdle {
            assertEquals(ComicLayoutMode.CONTINUOUS_PAGES, settings.comicLayout)
            assertEquals(0, settings.comicPageSpacingDp)
        }
    }

    @Test fun mangaStartsAtFirstPageAndSwipeRightAdvancesEvenInAnRtlLocale() {
        val reported = mutableListOf<ComicProgress>()
        val settings = ComicReaderSettings(direction = ComicReadingDirection.RIGHT_TO_LEFT, preloadAhead = 0)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Host(settings, reported)
            }
        }
        compose.waitUntil { reported.lastOrNull()?.itemIndex == 0 }
        compose.onNodeWithText("Page 0").assertIsDisplayed()
        compose.onNodeWithTag("comic-page-0-WHOLE").performTouchInput {
            swipeRight(startX = width * .2f, endX = width * .8f)
        }
        compose.waitUntil(10_000) { reported.lastOrNull()?.itemIndex == 1 }
        compose.onNodeWithText("Page 1").assertIsDisplayed()
    }

    @Test fun mangaVerticalPagingKeepsSourceOrder() {
        val reported = mutableListOf<ComicProgress>()
        compose.setContent {
            Host(
                ComicReaderSettings(
                    direction = ComicReadingDirection.RIGHT_TO_LEFT,
                    layout = ComicLayoutMode.VERTICAL_PAGED,
                    preloadAhead = 0,
                ),
                reported,
            )
        }
        compose.waitUntil { reported.lastOrNull()?.itemIndex == 0 }
        compose.onNodeWithTag("comic-page-0-WHOLE").performTouchInput { swipeUp() }
        compose.waitUntil { reported.lastOrNull()?.itemIndex == 1 }
    }

    @Test fun mangaContinuousReadingStartsAtTheFirstSourcePage() {
        val reported = mutableListOf<ComicProgress>()
        compose.setContent {
            Host(
                ComicReaderSettings(
                    direction = ComicReadingDirection.RIGHT_TO_LEFT,
                    layout = ComicLayoutMode.WEBTOON,
                ),
                reported,
            )
        }
        compose.waitUntil { reported.lastOrNull()?.itemIndex == 0 }
        compose.onNode(hasScrollAction()).performScrollToIndex(1)
        compose.waitUntil { reported.lastOrNull()?.itemIndex == 1 }
    }

    @Test fun doublePageWaitsForBothPagesAndKeepsSourceFocusWhenReturningToSingle() {
        val reported = mutableListOf<ComicProgress>()
        var ready by mutableStateOf(false)
        var settings by mutableStateOf(ComicReaderSettings(pageMode = ComicPageMode.DOUBLE, preloadAhead = 0))
        compose.setContent { Host(settings, reported, initial = 2, blocked = if (ready) null else 1) }
        compose.waitForIdle()
        assertTrue(reported.isEmpty())
        compose.onNodeWithText("Page 1").assertIsDisplayed()
        compose.onNodeWithText("Page 2").assertIsDisplayed()
        compose.runOnIdle { ready = true }
        compose.waitUntil { reported.lastOrNull()?.itemIndex == 2 }
        compose.runOnIdle { settings = settings.copy(pageMode = ComicPageMode.SINGLE) }
        compose.onNodeWithText("Page 2").assertIsDisplayed()
        compose.onNodeWithText("Page 1").assertIsNotDisplayed()
        assertTrue(reported.all { it.itemIndex == 2 })
    }

    @Test fun japaneseSpreadPlacesEarlierPageOnTheRight() {
        val reported = mutableListOf<ComicProgress>()
        compose.setContent {
            Host(
                ComicReaderSettings(
                    direction = ComicReadingDirection.RIGHT_TO_LEFT,
                    pageMode = ComicPageMode.DOUBLE,
                    preloadAhead = 0,
                ),
                reported,
                initial = 1,
            )
        }
        compose.waitUntil { reported.isNotEmpty() }
        val earlier = compose.onNodeWithTag("comic-page-1-WHOLE").fetchSemanticsNode().boundsInRoot
        val later = compose.onNodeWithTag("comic-page-2-WHOLE").fetchSemanticsNode().boundsInRoot
        assertTrue(earlier.left >= later.right)
    }

    @Test fun mangaSplitRestoresAndAdvancesBetweenHalvesBeforeTheNextSourcePage() {
        val reported = mutableListOf<ComicProgress>()
        compose.setContent {
            Host(
                ComicReaderSettings(
                    direction = ComicReadingDirection.RIGHT_TO_LEFT,
                    spreadMode = ComicSpreadMode.SPLIT,
                    preloadAhead = 0,
                ),
                reported,
                wide = 0,
            )
        }
        compose.onNodeWithTag("comic-page-0-RIGHT").assertIsDisplayed()
        compose.onNodeWithTag("comic-page-0-RIGHT").performTouchInput {
            swipeRight(startX = width * .2f, endX = width * .8f)
        }
        compose.waitUntil(10_000) { reported.lastOrNull()?.viewport?.x == .25f }
        assertEquals(0, reported.last().itemIndex)
        compose.onNodeWithTag("comic-page-0-LEFT").performTouchInput {
            swipeRight(startX = width * .2f, endX = width * .8f)
        }
        compose.waitUntil { reported.lastOrNull()?.itemIndex == 1 }
    }

    @Composable
    private fun Host(
        settings: ComicReaderSettings,
        reported: MutableList<ComicProgress>,
        initial: Int = 0,
        blocked: Int? = null,
        wide: Int? = null,
        saved: ComicProgress? = null,
        navigation: ComicPageNavigation? = null,
        onDisplay: (ComicPageDisplay) -> Unit = {},
        knownDimensions: Boolean = true,
        geometryReady: Boolean = true,
        tall: Int? = null,
    ) {
        val pages = remember(wide, tall, knownDimensions) {
            List(4) {
                ComicPage(
                    "page-$it",
                    "page-$it",
                    if (knownDimensions) if (it == wide) 200 else 100 else null,
                    if (knownDimensions) if (it == tall) 3000 else 150 else null,
                )
            }
        }
        ComicPageReaderHost(
            pages,
            0,
            saved ?: ComicProgress(0, initial),
            "chapter",
            settings,
            reported::add,
            Modifier.fillMaxSize(),
            navigation = navigation,
            onDisplay = onDisplay,
        ) {
                index,
                page,
                _,
                callbacks,
            ->
            LaunchedEffect(index, blocked, page.part, geometryReady, callbacks) {
                val ratio = (if (index == wide) 200f else 100f) / if (index == tall) 3000 else 150
                if (geometryReady) {
                    callbacks.onSourceAspectRatio?.invoke(ratio)
                    callbacks.onAspectRatio(if (page.part == ComicPagePart.WHOLE) ratio else ratio / 2f)
                }
                if (index != blocked) callbacks.onPosition(PageViewport())
            }
            Text("Page $index")
        }
    }

    @Test fun lateImageDimensionsCannotOverwriteASavedHalfWithTheWholePage() {
        val reported = mutableListOf<ComicProgress>()
        var geometryReady by mutableStateOf(false)
        val saved = ComicProgress(0, 1, viewport = PageViewport(x = .5f, comicPart = ComicPagePart.LEFT))
        compose.setContent {
            Host(
                ComicReaderSettings(
                    direction = ComicReadingDirection.RIGHT_TO_LEFT,
                    spreadMode = ComicSpreadMode.SPLIT,
                ),
                reported,
                wide = 1,
                saved = saved,
                knownDimensions = false,
                geometryReady = geometryReady,
            )
        }
        compose.waitForIdle()
        assertTrue(reported.isEmpty())
        compose.runOnIdle { geometryReady = true }
        compose.waitUntil { reported.lastOrNull()?.viewport?.comicPart == ComicPagePart.LEFT }
        compose.onNodeWithTag("comic-page-1-LEFT").assertIsDisplayed()
        assertTrue(reported.all { it.itemIndex == 1 && it.viewport?.comicPart == ComicPagePart.LEFT })
    }

    @Test fun modeSwitchesKeepTheOriginalSourceAndHalf() {
        val reported = mutableListOf<ComicProgress>()
        var settings by mutableStateOf(ComicReaderSettings(spreadMode = ComicSpreadMode.SPLIT))
        val saved = ComicProgress(0, 1, viewport = PageViewport(.75f, comicPart = ComicPagePart.RIGHT))
        compose.setContent { Host(settings, reported, wide = 1, saved = saved) }
        compose.onNodeWithTag("comic-page-1-RIGHT").assertIsDisplayed()
        compose.runOnIdle { settings = settings.copy(pageMode = ComicPageMode.DOUBLE) }
        compose.onNodeWithTag("comic-page-1-WHOLE").assertIsDisplayed()
        val beforeContinuous = reported.size
        compose.runOnIdle { settings = settings.copy(layout = ComicLayoutMode.WEBTOON) }
        compose.onNodeWithTag("fixed-continuous-ready").assertExists()
        compose.waitUntil { reported.size > beforeContinuous && reported.lastOrNull()?.itemIndex == 1 }
        compose.runOnIdle {
            settings = settings.copy(layout = ComicLayoutMode.HORIZONTAL_PAGED, pageMode = ComicPageMode.SINGLE)
        }
        compose.onNodeWithTag("comic-page-1-RIGHT").assertIsDisplayed()
        assertTrue(reported.all { it.itemIndex == 1 && it.viewport?.comicPart == ComicPagePart.RIGHT })
    }

    @Test fun navigationCommandsAndDisplayedPageLabelsAgreeOnSplitHalves() {
        val reported = mutableListOf<ComicProgress>()
        var navigation by mutableStateOf<ComicPageNavigation?>(null)
        var displayed by mutableStateOf<ComicPageDisplay?>(null)
        compose.setContent {
            Host(
                ComicReaderSettings(spreadMode = ComicSpreadMode.SPLIT),
                reported,
                initial = 1,
                wide = 1,
                navigation = navigation,
                onDisplay = { displayed = it },
            )
        }
        compose.waitUntil { displayed?.part == ComicPagePart.LEFT }
        compose.runOnIdle { navigation = ComicPageNavigation(1, true) }
        compose.waitUntil { displayed?.part == ComicPagePart.RIGHT }
        assertEquals("2/4 页 · 右半", displayed?.pageLabel)
        assertEquals(1, reported.last().itemIndex)
        compose.runOnIdle { navigation = ComicPageNavigation(2, true) }
        compose.waitUntil { displayed?.progress?.itemIndex == 2 }
        compose.runOnIdle { navigation = ComicPageNavigation(3, false) }
        compose.waitUntil { displayed?.part == ComicPagePart.RIGHT }
        assertEquals(1, reported.last().itemIndex)
    }
}
