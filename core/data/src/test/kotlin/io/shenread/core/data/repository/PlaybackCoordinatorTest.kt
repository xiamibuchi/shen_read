package io.shenread.core.data.repository

import io.shenread.core.model.book.PlaybackCommand
import io.shenread.core.model.book.PlaybackKind
import io.shenread.core.model.book.PlaybackSession
import org.junit.Assert.*
import org.junit.Test

class PlaybackCoordinatorTest {
    @Test fun startingSpeechAndAutomaticPageTurnEndEachOther() {
        val coordinator = PlaybackCoordinator()
        val commands = mutableListOf<PlaybackCommand>()
        coordinator.attach(PlaybackKind.SPEECH) { commands += it }
        coordinator.claim(PlaybackKind.SPEECH)
        var stops = 0
        val stop: () -> Unit = { stops++ }

        coordinator.beginAutoTurn(stop)
        assertEquals(listOf(PlaybackCommand.Stop), commands)
        coordinator.claim(PlaybackKind.SPEECH)
        coordinator.claim(PlaybackKind.SPEECH)
        assertEquals(1, stops)

        coordinator.beginAutoTurn(stop)
        coordinator.endAutoTurn(stop)
        coordinator.claim(PlaybackKind.SPEECH)
        assertEquals(1, stops)
    }

    @Test fun claimingSpeechPausesMediaAndIgnoresItsLateUpdates() {
        val coordinator = PlaybackCoordinator()
        val received = mutableListOf<PlaybackCommand>()
        coordinator.attach(PlaybackKind.MEDIA) { command ->
            received += command
            coordinator.publish(PlaybackKind.MEDIA, PlaybackSession(contentId = "old", playing = false))
        }
        coordinator.attach(PlaybackKind.SPEECH) {}
        coordinator.claim(PlaybackKind.MEDIA)
        coordinator.publish(PlaybackKind.MEDIA, PlaybackSession(contentId = "old", playing = true))
        coordinator.claim(PlaybackKind.SPEECH)
        coordinator.publish(PlaybackKind.SPEECH, PlaybackSession(contentId = "text", textFraction = .4f))
        coordinator.publish(PlaybackKind.MEDIA, PlaybackSession(contentId = "late", positionMs = 1000))
        assertEquals(listOf(PlaybackCommand.Pause), received)
        assertEquals("text", coordinator.state.value.contentId)
        assertEquals(.4f, coordinator.state.value.textFraction)
        assertEquals(0L, coordinator.state.value.positionMs)
    }

    @Test fun detachedServicesCannotReceiveCommandsOrClearAnotherDriver() {
        val coordinator = PlaybackCoordinator()
        var calls = 0
        coordinator.attach(PlaybackKind.MEDIA) { calls++ }
        coordinator.attach(PlaybackKind.SPEECH) {}
        coordinator.claim(PlaybackKind.MEDIA)
        coordinator.claim(PlaybackKind.SPEECH)
        coordinator.detach(PlaybackKind.MEDIA)
        coordinator.command(PlaybackCommand.Play)
        assertTrue(coordinator.owns(PlaybackKind.SPEECH))
        assertEquals(1, calls)
        coordinator.detach(PlaybackKind.SPEECH)
        coordinator.command(PlaybackCommand.Play)
        assertNull(coordinator.state.value.kind)
    }
}
