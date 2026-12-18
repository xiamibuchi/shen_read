@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import com.google.gson.Gson
import io.shenread.core.model.book.ReadingLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebProgressProtocolTest {
    private val owner = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
    private val phone = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"
    private val first = "cccccccc-cccc-cccc-cccc-cccccccccccc"
    private val second = "dddddddd-dddd-dddd-dddd-dddddddddddd"
    private val request = "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee"
    private val position = ReadingLocator("revision", 10, 0, offsetInChapter = 10)
    private fun journal() = WebProgressProtocol.fresh("a".repeat(64), phone, position, 1)
    private fun open(id: String = first) = WebProgressProtocol.open(journal(), owner, "电脑", id, 2)

    @Test fun merelyOpeningAndRefreshingNeverCreatesAReadingAction() {
        val before = journal()
        val opened = WebProgressProtocol.open(before, owner, "电脑", first, 2)
        assertEquals(before.events, opened.events)
        assertEquals(before.accepted, opened.accepted)
        assertEquals(before.current, opened.current)
        assertEquals("READY", WebProgressProtocol.view(opened, opened.tabs.single()).status)
    }

    @Test fun twoTabsFromOneStableBrowserRemainConcurrent() {
        val opened = WebProgressProtocol.open(open(), owner, "电脑", second, 3)
        val left = WebProgressProtocol.event(opened, opened.tabs.first(), position.copy(offset = 100), 4)
        val right = WebProgressProtocol.event(opened, opened.tabs.last(), position.copy(offset = 2), 5)
        val merged = WebProgressProtocol.append(WebProgressProtocol.append(opened, left), right)
        assertEquals(setOf(left.id, right.id), merged.events.map { it.id }.toSet())
        assertEquals(1L, left.clock[first])
        assertEquals(1L, right.clock[second])
    }

    @Test fun aPhoneActionAfterOpeningPreventsAutomaticOverwriteAndPreservesBothPositions() {
        val opened = open()
        val changed = WebProgressProtocol.observe(opened, position.copy(offset = 80), 3)
        val tab = changed.tabs.single()
        assertEquals("AVAILABLE", WebProgressProtocol.view(changed, tab).status)
        val browser = WebProgressProtocol.event(changed, tab, position.copy(offset = 20), 4)
        assertFalse(WebProgressProtocol.canSave(changed, tab, browser))
        val appended = WebProgressProtocol.append(changed, browser)
        val (next, receipt) = WebProgressProtocol.finish(appended, tab, browser, 1, request, "hash", false, 5)
        assertEquals(80L, next.current?.offset)
        assertEquals(2, next.events.size)
        assertEquals("CONFLICT", receipt.status)
        assertTrue(next.tabs.single().blocked)
    }

    @Test fun aSuccessfulActionAdvancesOnlyItsOwnSessionBase() {
        val opened = WebProgressProtocol.open(open(), owner, "电脑", second, 3)
        val tab = opened.tabs.first()
        val action = WebProgressProtocol.event(opened, tab, position.copy(offset = 30), 4)
        val (saved, receipt) = WebProgressProtocol.finish(
            WebProgressProtocol.append(opened, action),
            tab,
            action,
            1,
            request,
            "hash",
            true,
            5,
        )
        assertEquals("SAVED", receipt.status)
        assertEquals(action.locator, saved.tabs.first().base)
        assertEquals(position, saved.tabs.last().base)
        assertEquals("AVAILABLE", WebProgressProtocol.view(saved, saved.tabs.last()).status)
    }

    @Test fun durableReceiptReturnsWithoutReplayingTheReadingWrite() {
        val opened = open()
        val tab = opened.tabs.single()
        val action = WebProgressProtocol.event(opened, tab, position.copy(offset = 30), 3)
        val (saved, result) = WebProgressProtocol.finish(
            WebProgressProtocol.append(opened, action),
            tab,
            action,
            1,
            request,
            "hash",
            true,
            4,
        )
        val restarted = Gson().fromJson(Gson().toJson(saved), WebProgressJournal::class.java)
        assertEquals(result, WebProgressProtocol.receipt(restarted, restarted.tabs.single(), request, 1, "hash"))
        assertThrows(IllegalArgumentException::class.java) {
            WebProgressProtocol.receipt(restarted, restarted.tabs.single(), request, 1, "changed payload")
        }
    }

    @Test fun aSkippedOrStaleSequenceCannotBeTreatedAsANewAction() {
        val opened = open()
        val tab = opened.tabs.single()
        assertThrows(IllegalArgumentException::class.java) {
            WebProgressProtocol.receipt(opened, tab, request, 2, "hash")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WebProgressProtocol.receipt(opened, tab, request, 0, "hash")
        }
        assertEquals(null, WebProgressProtocol.receipt(opened, tab, request, 1, "hash"))
    }

    @Test fun aLateReopenCannotResetATabsBaseOrClearItsConflict() {
        val opened = open()
        val changed = WebProgressProtocol.observe(opened, position.copy(offset = 80), 3)
        val reopened = WebProgressProtocol.open(changed, owner, "改名电脑", first, 4)
        assertEquals(position, reopened.tabs.single().base)
        assertEquals("AVAILABLE", WebProgressProtocol.view(reopened, reopened.tabs.single()).status)
        assertThrows(IllegalArgumentException::class.java) {
            WebProgressProtocol.open(changed, second, "另一个设备", first, 4)
        }
    }

    @Test fun explicitBackwardChoiceDominatesAllDisplayedHeadsAndRetainsTheirHistory() {
        val opened = WebProgressProtocol.open(open(), owner, "电脑", second, 3)
        val left = WebProgressProtocol.event(opened, opened.tabs.first(), position.copy(offset = 100), 4)
        val right = WebProgressProtocol.event(opened, opened.tabs.last(), position.copy(offset = 2), 5)
        val conflict = WebProgressProtocol.append(WebProgressProtocol.append(opened, left), right)
        val choice = WebProgressProtocol.event(conflict, conflict.tabs.first(), right.locator, 6, merge = true)
        val resolved = WebProgressProtocol.append(conflict, choice)
        assertEquals(listOf(choice), resolved.events)
        assertTrue(resolved.history.containsAll(listOf(left, right)))
        // Replayed old branches cannot undo an explicit decision.
        assertEquals(listOf(choice), WebProgressProtocol.append(resolved, left).events)
    }

    @Test fun laterActionsInAConflictingTabReplaceItsCandidateWithoutLosingThePhoneBranch() {
        val changed = WebProgressProtocol.observe(open(), position.copy(offset = 80), 3)
        val tab = changed.tabs.single()
        val firstAction = WebProgressProtocol.event(changed, tab, position.copy(offset = 20), 4)
        val (conflicted, _) = WebProgressProtocol.finish(
            WebProgressProtocol.append(changed, firstAction),
            tab,
            firstAction,
            1,
            request,
            "first",
            false,
            5,
        )
        val secondAction = WebProgressProtocol.event(
            conflicted,
            conflicted.tabs.single(),
            position.copy(offset = 25),
            6,
        )
        val next = WebProgressProtocol.append(conflicted, secondAction)
        assertEquals(2, next.events.size)
        assertFalse(next.events.contains(firstAction))
        assertTrue(next.history.contains(firstAction))
        assertNotNull(next.events.find { it.deviceId == phone })
    }

    @Test fun choosingTheSamePhoneCoordinatesStillFencesOtherOldBrowserTabs() {
        val opened = WebProgressProtocol.open(open(), owner, "电脑", second, 3)
        val tab = opened.tabs.first()
        val chosen = WebProgressProtocol.event(opened, tab, position, 4, merge = true)
        val (resolved, _) = WebProgressProtocol.finish(
            WebProgressProtocol.append(opened, chosen),
            tab,
            chosen,
            1,
            request,
            "hash",
            true,
            5,
        )
        assertEquals(position, resolved.current)
        assertEquals(position, resolved.tabs.last().base)
        assertEquals("AVAILABLE", WebProgressProtocol.view(resolved, resolved.tabs.last()).status)
    }

    @Test fun historicalIdentityEquivocationIsRejectedAndAcceptedAncestorsCannotBecomeHeadsAgain() {
        val initial = journal()
        val original = initial.events.single()
        var current = initial
        repeat(160) { index ->
            current = WebProgressProtocol.observe(current, position.copy(offset = index + 20L), index + 2L)
        }
        assertTrue(current.history.size <= 128)
        val accepted = current.events.single()
        assertEquals(listOf(accepted), WebProgressProtocol.append(current, original).events)
        val retained = current.history.last()
        assertThrows(IllegalArgumentException::class.java) {
            WebProgressProtocol.append(current, retained.copy(locator = retained.locator.copy(offset = 999)))
        }
        assertEquals(accepted.clock, current.accepted)
    }
}
