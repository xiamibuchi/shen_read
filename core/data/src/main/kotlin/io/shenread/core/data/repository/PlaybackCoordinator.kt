package io.shenread.core.data.repository

import io.shenread.core.model.book.PlaybackCommand
import io.shenread.core.model.book.PlaybackKind
import io.shenread.core.model.book.PlaybackSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Main-thread arbiter for the media and speech drivers; only one driver owns playback controls. */
@Singleton
class PlaybackCoordinator @Inject constructor() {
    private val commands = mutableMapOf<PlaybackKind, (PlaybackCommand) -> Unit>()
    private val snapshots = mutableMapOf<PlaybackKind, PlaybackSession>()
    private val current = MutableStateFlow(PlaybackSession())
    val state = current.asStateFlow()
    private val mediaState = MutableStateFlow(PlaybackSession(kind = PlaybackKind.MEDIA))
    val media = mediaState.asStateFlow()
    private val speechState = MutableStateFlow(PlaybackSession(kind = PlaybackKind.SPEECH))
    val speech = speechState.asStateFlow()
    private var stopAutoTurn: (() -> Unit)? = null

    fun beginAutoTurn(stop: () -> Unit) {
        if (stopAutoTurn !== stop) stopAutoTurn?.invoke()
        stopAutoTurn = stop
        commands[PlaybackKind.SPEECH]?.invoke(PlaybackCommand.Stop)
    }

    fun endAutoTurn(stop: () -> Unit) {
        if (stopAutoTurn === stop) stopAutoTurn = null
    }

    fun attach(kind: PlaybackKind, command: (PlaybackCommand) -> Unit) {
        commands[kind] = command
    }

    fun claim(kind: PlaybackKind) {
        check(kind in commands) { "播放引擎尚未就绪" }
        if (kind == PlaybackKind.SPEECH) {
            val stop = stopAutoTurn
            stopAutoTurn = null
            stop?.invoke()
        }
        val previous = current.value.kind
        if (previous == kind) return
        // Publish ownership before pausing: callbacks from the old driver cannot reclaim the controls.
        current.value = snapshots[kind] ?: PlaybackSession(kind = kind)
        if (previous != null) commands[previous]?.invoke(PlaybackCommand.Pause)
    }

    fun publish(kind: PlaybackKind, snapshot: PlaybackSession) {
        val value = snapshot.copy(kind = kind)
        snapshots[kind] = value
        if (kind == PlaybackKind.MEDIA) mediaState.value = value else speechState.value = value
        if (current.value.kind == kind) current.value = value
    }

    fun command(command: PlaybackCommand) {
        val kind = current.value.kind ?: return
        commands[kind]?.invoke(command)
    }

    fun command(kind: PlaybackKind, contentId: String?, command: PlaybackCommand) {
        if (contentId == null || snapshots[kind]?.contentId != contentId) return
        if (command == PlaybackCommand.Play) claim(kind)
        commands[kind]?.invoke(command)
    }

    fun detach(kind: PlaybackKind) {
        commands.remove(kind)
        snapshots.remove(kind)
        if (kind == PlaybackKind.MEDIA) {
            mediaState.value = PlaybackSession(kind = kind)
        } else {
            speechState.value = PlaybackSession(kind = kind)
        }
        if (current.value.kind == kind) current.value = PlaybackSession()
    }

    fun owns(kind: PlaybackKind): Boolean = current.value.kind == kind
}
