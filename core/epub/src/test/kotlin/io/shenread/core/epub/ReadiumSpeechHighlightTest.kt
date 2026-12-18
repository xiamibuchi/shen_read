package io.shenread.core.epub

import io.mockk.*
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.Decoration
import org.readium.r2.shared.util.Url

@OptIn(ExperimentalCoroutinesApi::class)
class ReadiumSpeechHighlightTest {
    @Before fun stubAndroidUrlParser() {
        mockkObject(Url.Companion)
        every { Url(any<String>()) } returns mockk<Url>(relaxed = true)
    }

    @After fun restoreUrlParser() {
        unmockkObject(Url.Companion)
    }

    @Test fun rangeUpdatesKeepOneParagraphAndClearOnlyTheSpeechGroup() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val target = mockk<DecorableNavigator>(relaxed = true)
        val batches = mutableListOf<List<Decoration>>()
        val groups = mutableListOf<String>()
        coEvery { target.applyDecorations(capture(batches), capture(groups)) } just Runs
        val highlight = ReadiumSpeechHighlight()
        try {
            highlight.attach(target)
            val paragraph = EpubLocation("chapter.xhtml", cssSelector = "#p15", highlight = "甲乙。")
            assertTrue(highlight.show(paragraph))
            advanceUntilIdle()
            assertFalse(highlight.show(paragraph.copy()))
            advanceUntilIdle()
            assertEquals(1, batches.count { it.isNotEmpty() })
            assertEquals("#p15", batches.first().single().locator.locations["cssSelector"])
            assertEquals("甲乙。", batches.first().single().locator.text.highlight)
            assertTrue(highlight.show(null))
            advanceUntilIdle()
            assertTrue(batches.last().isEmpty())
            assertTrue(groups.all { it == "shenread.speech.transient" })
        } finally {
            highlight.close()
            advanceUntilIdle()
            Dispatchers.resetMain()
        }
    }

    @Test fun newNavigatorRestoresParagraphAndCloseRejectsLateUpdates() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val first = mockk<DecorableNavigator>(relaxed = true)
        val next = mockk<DecorableNavigator>(relaxed = true)
        val batches = mutableListOf<List<Decoration>>()
        coEvery { next.applyDecorations(capture(batches), any()) } just Runs
        val highlight = ReadiumSpeechHighlight()
        try {
            highlight.attach(first)
            highlight.show(EpubLocation("chapter.xhtml", cssSelector = "#p1"))
            advanceUntilIdle()
            highlight.attach(next)
            advanceUntilIdle()
            assertEquals("#p1", batches.single().single().locator.locations["cssSelector"])
            coVerify { first.applyDecorations(emptyList(), "shenread.speech.transient") }
            highlight.close()
            advanceUntilIdle()
            val count = batches.size
            highlight.show(EpubLocation("chapter.xhtml", cssSelector = "#p2"))
            highlight.attach(first)
            advanceUntilIdle()
            assertEquals(count, batches.size)
        } finally {
            highlight.close()
            advanceUntilIdle()
            Dispatchers.resetMain()
        }
    }
}
