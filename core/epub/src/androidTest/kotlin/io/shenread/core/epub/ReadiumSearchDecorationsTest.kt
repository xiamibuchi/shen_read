package io.shenread.core.epub

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.Decoration
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import kotlin.reflect.KClass

@RunWith(AndroidJUnit4::class)
class ReadiumSearchDecorationsTest {
    private val first = EpubLocation("chapter.xhtml", cssSelector = "#first", highlight = "山海")

    @Test fun selectingAnotherHitReplacesSingleTransientDecorationAndClearRemovesIt() = runBlocking {
        withContext(Dispatchers.Main) {
            val navigator = RecordingNavigator()
            val controller = ReadiumSearchDecorations()
            controller.attach(navigator)
            controller.highlight(first)
            assertEquals("山海", navigator.applied.last().single().locator.text.highlight)
            assertTrue(navigator.applied.last().single().style is Decoration.Style.Highlight)
            controller.highlight(first.copy(cssSelector = "#second", highlight = "经文"))
            assertEquals(1, navigator.applied.last().size)
            assertEquals("经文", navigator.applied.last().single().locator.text.highlight)
            assertEquals(1, navigator.groups.distinct().size)
            controller.clear()
            assertTrue(navigator.applied.last().isEmpty())
            controller.close()
        }
    }

    @Test fun clearingCancelsPendingHighlightInsteadOfReintroducingItLater() = runBlocking {
        withTimeout(5_000) {
            withContext(Dispatchers.Main) {
                val navigator = RecordingNavigator(blockHighlights = true)
                val controller = ReadiumSearchDecorations()
                controller.attach(navigator)
                controller.highlight(first)
                navigator.started.await()
                controller.clear()
                navigator.gate.complete(Unit)
                navigator.cleared.await()
                assertTrue(navigator.applied.all { it.isEmpty() })
                controller.close()
            }
        }
    }

    @Test fun detachAndCloseClearOnlyDedicatedSearchGroup() = runBlocking {
        withContext(Dispatchers.Main) {
            val old = RecordingNavigator()
            val current = RecordingNavigator()
            val controller = ReadiumSearchDecorations()
            controller.attach(old)
            controller.highlight(first)
            controller.attach(current)
            assertTrue(old.applied.last().isEmpty())
            assertTrue(current.applied.isEmpty())
            controller.highlight(first)
            controller.close()
            assertTrue(current.applied.last().isEmpty())
            assertEquals(listOf("shenread.search.transient"), current.groups.distinct())
        }
    }

    @Test fun closeLetsSuspendingSdkClearFinishBeforeCancellingControllerScope() = runBlocking {
        withTimeout(5_000) {
            withContext(Dispatchers.Main) {
                val navigator = RecordingNavigator(blockClears = true)
                val controller = ReadiumSearchDecorations()
                controller.attach(navigator)
                controller.highlight(first)
                controller.close()
                navigator.clearStarted.await()
                navigator.clearGate.complete(Unit)
                navigator.cleared.await()
                assertTrue(navigator.applied.last().isEmpty())
                controller.highlight(first)
                assertTrue(navigator.applied.last().isEmpty())
            }
        }
    }

    private class RecordingNavigator(
        private val blockHighlights: Boolean = false,
        private val blockClears: Boolean = false,
    ) : DecorableNavigator {
        override val currentLocator = MutableStateFlow(Locator(Url("chapter.xhtml")!!, MediaType.XHTML))
        val applied = mutableListOf<List<Decoration>>()
        val groups = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val cleared = CompletableDeferred<Unit>()
        val clearStarted = CompletableDeferred<Unit>()
        val clearGate = CompletableDeferred<Unit>()
        override fun go(locator: Locator, animated: Boolean) = true
        override fun go(link: Link, animated: Boolean) = true
        override suspend fun applyDecorations(decorations: List<Decoration>, group: String) {
            if (decorations.isNotEmpty() && blockHighlights) {
                started.complete(Unit)
                gate.await()
            }
            if (decorations.isEmpty() && blockClears) {
                clearStarted.complete(Unit)
                clearGate.await()
            }
            applied += decorations
            groups += group
            if (decorations.isEmpty()) cleared.complete(Unit)
        }
        override fun <T : Decoration.Style> supportsDecorationStyle(style: KClass<T>) = true
        override fun addDecorationListener(group: String, listener: DecorableNavigator.Listener) = Unit
        override fun removeDecorationListener(listener: DecorableNavigator.Listener) = Unit
    }
}
