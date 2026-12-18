@file:Suppress("MagicNumber")

package io.shenread.app

import androidx.compose.ui.test.*
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import org.junit.Assert.*

internal fun ContinuousReadingWorkflowTest.verifyCrossPartEpubSearch() = workflow("epub", createFixture = {
        file,
        title,
    ->
    epubFixture(file, title, paragraphCount = 12_000)
}) {
        deps,
        id,
        _,
        activity,
    ->
    compose.waitUntil(60_000) {
        compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
    }
    waitEpubModeReady(activity, ReaderPageTurnEffect.SCROLL)
    val last = firstEpubChunkLastParagraph()
    val query = "后续读的正文。\n第 1 节，第 " + (last + 1) + " 段。"
    showContinuousChrome(activity)
    compose.onNodeWithTag("book-search-open").performClick()
    compose.onNodeWithTag("book-search-query").performTextReplacement(query)
    compose.onNodeWithTag("book-search-query").performImeAction()
    compose.waitUntil(60_000) { compose.onAllNodesWithText("找到 1 处").fetchSemanticsNodes().isNotEmpty() }
    val hit = SemanticsMatcher("search result") { node ->
        node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { "" }
            .startsWith("book-search-hit:")
    }
    compose.onAllNodes(hit)[0].performClick()
    compose.waitUntil(30_000) { largeEpubTargetVisible("p" + last) }
    compose.waitUntil(15_000) {
        kotlinx.coroutines.runBlocking { deps.positions().position(id)?.epub?.cssSelector == "#p" + last }
    }
    activity.recreate()
    compose.waitUntil(30_000) { largeEpubTargetVisible("p" + last) }
}

internal fun ContinuousReadingWorkflowTest.verifyChunkedEpubModes() = workflow("epub", createFixture = { file, title ->
    epubFixture(file, title, paragraphCount = 12_000)
}) {
        deps,
        id,
        settings,
        activity,
    ->
    var expectedParagraph = 0
    for ((index, effect) in ReaderPageTurnEffect.entries.withIndex()) {
        settings.update(ReaderSettings(pageTurnEffect = effect))
        waitEpubModeReady(activity, effect)
        captureEpubFailureState(activity, "mode-${effect.name}")
        val paragraph = if (index % 2 == 0) 11990 else 6000
        expectedParagraph = paragraph
        showContinuousChrome(activity)
        compose.onNodeWithTag("book-search-open").performClick()
        compose.onNodeWithTag("book-search-query").performTextReplacement("第 1 节，第 " + paragraph + " 段。")
        compose.onNodeWithTag("book-search-query").performImeAction()
        compose.waitUntil(60_000) { compose.onAllNodesWithText("找到 1 处").fetchSemanticsNodes().isNotEmpty() }
        val hit = SemanticsMatcher("search result") { node ->
            node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { "" }
                .startsWith("book-search-hit:")
        }
        compose.onAllNodes(hit)[0].performClick()
        try {
            waitStableEpubTarget("p$paragraph")
        } catch (failure: Throwable) {
            captureEpubTargetState(activity, "target-failed-${effect.name}", "p$paragraph")
            java.io.File(
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
                "epub-five-search-${effect.name}.txt",
            ).appendText("\nsaved=" + deps.positions().position(id))
            throw failure
        }
        compose.waitUntil(15_000) {
            kotlinx.coroutines.runBlocking {
                val saved = deps.positions().position(id)?.epub
                saved?.cssSelector?.contains("#p" + paragraph) == true ||
                    kotlin.math.abs((saved?.progression ?: 0.0) - paragraph / 12_000.0) < .05
            }
        }
        val location = requireNotNull(deps.positions().position(id)?.epub)
        assertFalse(location.href.contains("_shenread_part="))
        assertFalse(location.cssSelector.orEmpty().contains("shenread-node-"))
        assertTrue("必须保存原章节定位：" + location, location.cssSelector != null || (location.progression ?: 0.0) > .4)
        assertTrue(largeEpubLiveParagraphCount() < 500)
    }
    val savedBeforeRecreate = deps.positions().position(id)
    activity.recreate()
    try {
        waitStableEpubTarget("p$expectedParagraph")
    } catch (failure: Throwable) {
        captureEpubTargetState(activity, "recreate-failed", "p$expectedParagraph")
        java.io.File(
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "epub-five-recreate-positions.txt",
        ).writeText("before=$savedBeforeRecreate\nafter=" + deps.positions().position(id))
        throw failure
    }
}

internal fun ContinuousReadingWorkflowTest.verifyEpubSearchAnchorReflow() = workflow("epub", createFixture = {
        file,
        title,
    ->
    epubFixture(file, title, paragraphCount = 3000)
}) {
        deps,
        id,
        settings,
        activity,
    ->
    val initial = ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.COVER)
    settings.update(initial)
    waitEpubModeReady(activity, ReaderPageTurnEffect.COVER)
    showContinuousChrome(activity)
    compose.onNodeWithTag("book-search-open").performClick()
    compose.onNodeWithTag("book-search-query").performTextReplacement("第 1 节，第 1500 段。")
    compose.onNodeWithTag("book-search-query").performImeAction()
    compose.waitUntil(60_000) { compose.onAllNodesWithText("找到 1 处").fetchSemanticsNodes().isNotEmpty() }
    val hit = SemanticsMatcher("search result") { node ->
        node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { "" }
            .startsWith("book-search-hit:")
    }
    compose.onAllNodes(hit)[0].performClick()
    waitStableEpubTarget("p1500")
    compose.waitUntil(15_000) {
        kotlinx.coroutines.runBlocking { deps.positions().position(id)?.epub?.cssSelector == "#p1500" }
    }
    val oldFont = largeEpubTargetFontSize("p1500")
    // Opening the toolbar is not a request to abandon the current text anchor.
    showContinuousChrome(activity)
    settings.update(initial.copy(textSizeSp = 26f))
    compose.waitUntil(15_000) { largeEpubTargetFontSize("p1500").let { it.isNotEmpty() && it != oldFont } }
    waitStableEpubTarget("p1500")
    activity.recreate()
    waitEpubModeReady(activity, ReaderPageTurnEffect.COVER)
    waitStableEpubTarget("p1500")
    for (attempt in 0 until 6) {
        realEpubSwipe(horizontal = true)
        compose.waitForIdle()
        if (!largeEpubTargetVisible("p1500")) break
    }
    compose.waitUntil(15_000) {
        !largeEpubTargetVisible("p1500") && kotlinx.coroutines.runBlocking {
            deps.positions().position(id)?.epub?.cssSelector != "#p1500"
        }
    }
    // A subsequent reflow must follow the user's new reading position, not the old search hit.
    val enlargedFont = largeEpubTargetFontSize("p1500")
    settings.update(initial.copy(textSizeSp = 32f))
    compose.waitUntil(15_000) { largeEpubTargetFontSize("p1500").let { it.isNotEmpty() && it != enlargedFont } }
    var absentSince: Long? = null
    compose.waitUntil(15_000) {
        val now = android.os.SystemClock.uptimeMillis()
        if (largeEpubTargetVisible("p1500", "第 1 节，第 1500 段。")) {
            absentSince = null
            false
        } else {
            now - (absentSince ?: now.also { absentSince = it }) >= 500
        }
    }
}
