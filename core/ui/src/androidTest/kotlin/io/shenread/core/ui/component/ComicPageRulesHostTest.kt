package io.shenread.core.ui.component

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.shenread.core.comic.*
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.comic.ComicPageRule
import io.shenread.core.model.settings.ComicSpreadMode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ComicPageRulesHostTest {
    @get:Rule val compose = createComposeRule()

    @Test fun temporaryWholePreviewDoesNotCommitProgressAndReturnsToTheSavedHalfAndZoom() {
        val reported = mutableListOf<ComicProgress>()
        var preview by mutableStateOf<String?>(null)
        val saved = ComicProgress(0, 0, viewport = PageViewport(.75f, .6f, 2f, ComicPagePart.RIGHT))
        compose.setContent {
            ComicPageReaderHost(
                listOf(ComicPage("scan", "scan", 1200, 800)), 0, saved, "scan-book",
                ComicReaderSettings(
                    direction = ComicReadingDirection.RIGHT_TO_LEFT,
                    spreadMode = ComicSpreadMode.SPLIT,
                ),
                reported::add, Modifier.fillMaxSize(), previewPageId = preview, onClosePreview = { preview = null },
            ) { _, page, _, events ->
                LaunchedEffect(page.part, events) {
                    events.onSourceAspectRatio?.invoke(1.5f)
                    events.onAspectRatio(if (page.part == ComicPagePart.WHOLE) 1.5f else .75f)
                    events.onPosition(events.initialViewport ?: PageViewport())
                }
                Text("Source ${page.part}")
            }
        }
        compose.waitUntil(10_000) { reported.isNotEmpty() }
        val before = reported.last()
        val commits = reported.size
        compose.runOnIdle { preview = "scan" }
        compose.onNodeWithText("Source WHOLE").assertIsDisplayed()
        compose.runOnIdle { assertEquals(commits, reported.size) }
        compose.onNodeWithTag("comic-close-whole-preview").performClick()
        compose.onNodeWithText("Source RIGHT").assertIsDisplayed()
        compose.waitUntil(10_000) { reported.size > commits }
        assertEquals(before.viewport, reported.last().viewport)
    }

    @Test fun aPortraitForcedHalfAnchorSurvivesKeepingWholeAndSplittingAgain() {
        val reported = mutableListOf<ComicProgress>()
        var choice by mutableStateOf(ComicPageRule.SPLIT)
        compose.setContent {
            ComicPageReaderHost(
                listOf(ComicPage("square", "square", 900, 1000)),
                0,
                ComicProgress(0, 0, viewport = PageViewport(.75f, comicPart = ComicPagePart.RIGHT)),
                "square-book",
                ComicReaderSettings(direction = ComicReadingDirection.RIGHT_TO_LEFT),
                reported::add,
                Modifier.fillMaxSize(),
                pageRules = mapOf("square" to choice),
            ) { _, page, _, events ->
                LaunchedEffect(page.part, events) {
                    events.onSourceAspectRatio?.invoke(.9f)
                    events.onAspectRatio(if (page.part == ComicPagePart.WHOLE) .9f else .45f)
                    events.onPosition(PageViewport())
                }
                Text("Square ${page.part}")
            }
        }
        compose.waitUntil(10_000) { reported.lastOrNull()?.viewport?.comicPart == ComicPagePart.RIGHT }
        compose.runOnIdle { choice = ComicPageRule.KEEP }
        compose.onNodeWithText("Square WHOLE").assertIsDisplayed()
        compose.waitForIdle()
        compose.runOnIdle { choice = ComicPageRule.SPLIT }
        compose.onNodeWithText("Square RIGHT").assertIsDisplayed()
        assertTrue(reported.all { it.viewport?.comicPart == ComicPagePart.RIGHT })
    }
}
