package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class EpubNotesTest {
    private val origin = EpubLocation("chapter.xhtml", progression = .4)
    private fun content(href: String, semantic: Boolean = true) = EpubNoteContent(href, "<b>注释</b>", "书内注释", semantic)

    @Test fun notesAndNestedLinksNeverNavigateAndKeepIndependentBackHistory() = runTest {
        var navigations = 0
        val notes = EpubNotes(this, { content(it) }, { origin })
        notes.activate("notes.xhtml#one", true) { navigations++ }
        runCurrent()
        val first = notes.state.value!!
        notes.follow(first.id, "#two")
        runCurrent()
        assertEquals("notes.xhtml#two", notes.state.value!!.href)
        assertTrue(notes.state.value!!.canGoBack)
        notes.back()
        assertEquals(first.href, notes.state.value!!.href)
        assertEquals(0, navigations)
        assertEquals(.4, origin.progression!!, 0.0)
    }

    @Test fun ordinaryChapterAnchorFallsBackButMissingExplicitNoteNeverDoes() = runTest {
        var navigations = 0
        val notes = EpubNotes(this, { if (it.endsWith("missing")) null else content(it, false) }, { origin })
        notes.activate("chapter.xhtml#heading", false) { navigations++ }
        runCurrent()
        assertEquals(1, navigations)
        assertNull(notes.state.value)
        notes.activate("notes.xhtml#missing", true) { navigations++ }
        runCurrent()
        assertNotNull(notes.state.value!!.error)
        assertEquals(1, navigations)
    }

    @Test fun closeAndMainNavigationDiscardLateAsyncResults() = runTest {
        var current = origin
        var pending = CompletableDeferred<EpubNoteContent?>()
        val notes = EpubNotes(this, { pending.await() }, { current })
        notes.activate("notes.xhtml#one", true) {}
        runCurrent()
        notes.dismiss()
        pending.complete(content("notes.xhtml#one"))
        runCurrent()
        assertNull(notes.state.value)
        pending = CompletableDeferred()
        notes.activate("notes.xhtml#two", true) {}
        runCurrent()
        current = origin.copy(progression = .8)
        pending.complete(content("notes.xhtml#two"))
        runCurrent()
        assertNull(notes.state.value)
    }

    @Test fun failedNestedLinkCanReturnToTheNoteAlreadyOpen() = runTest {
        val notes = EpubNotes(this, { if (it.endsWith("bad")) null else content(it) }, { origin })
        notes.activate("notes.xhtml#one", true) {}
        runCurrent()
        notes.follow(notes.state.value!!.id, "#bad")
        runCurrent()
        assertNotNull(notes.state.value!!.error)
        assertTrue(notes.state.value!!.canGoBack)
        notes.back()
        assertEquals("notes.xhtml#one", notes.state.value!!.href)
        assertNull(notes.state.value!!.error)
    }

    @Test fun routedFragmentsInNestedDirectoriesDoNotRepeatTheDirectory() = runTest {
        val notes = EpubNotes(this, { content(it) }, { origin })
        notes.activate("OEBPS/text/notes.xhtml#one", true) {}
        runCurrent()
        val route = EpubNoteUrls.link("OEBPS/text/notes.xhtml#two")
        val target = EpubNoteUrls.linkTarget(route)!!
        notes.follow(notes.state.value!!.id, EpubNoteUrls.absolute(target))
        runCurrent()
        assertEquals("OEBPS/text/notes.xhtml#two", notes.state.value!!.href)
        notes.back()
        assertEquals("OEBPS/text/notes.xhtml#one", notes.state.value!!.href)
    }
}
