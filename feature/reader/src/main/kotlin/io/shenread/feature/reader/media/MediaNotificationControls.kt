package io.shenread.feature.reader.media

import android.os.Bundle
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.shenread.core.model.book.PlaybackCommand
import io.shenread.core.model.book.PlaybackSession

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class MediaNotificationControls(
    private val state: () -> PlaybackSession,
    private val send: (PlaybackCommand) -> Unit,
) : MediaSession.Callback {
    private var lastButtons = emptyList<CommandButton>()

    override fun onConnectAsync(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): ListenableFuture<MediaSession.ConnectionResult> {
        if (!controller.isTrusted && !session.isMediaNotificationController(controller)) {
            return super.onConnectAsync(session, controller)
        }
        return Futures.immediateFuture(
            MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(PREVIOUS).add(NEXT).add(REWIND).add(FORWARD).build(),
                ).build(),
        )
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        val current = state()
        val command = when (customCommand) {
            PREVIOUS -> PlaybackCommand.Previous.takeIf { current.hasPrevious }
            NEXT -> PlaybackCommand.Next.takeIf { current.hasNext }
            REWIND -> seek(current, -SEEK_MS)
            FORWARD -> seek(current, SEEK_MS)
            else -> null
        }
        if (command != null) send(command)
        return Futures.immediateFuture(
            SessionResult(
                if (command ==
                    null
                ) {
                    SessionResult.RESULT_ERROR_NOT_SUPPORTED
                } else {
                    SessionResult.RESULT_SUCCESS
                },
            ),
        )
    }

    fun update(session: MediaSession, current: PlaybackSession) {
        val canSeek = current.seekable && current.durationMs > 0 && !current.live
        val buttons = buildList {
            if (current.hasPrevious) {
                add(previousButton)
            } else if (canSeek) {
                add(rewindButton)
            }
            if (current.hasNext) {
                add(nextButton)
            } else if (canSeek) {
                add(forwardButton)
            }
        }
        if (lastButtons != buttons) {
            lastButtons = buttons
            session.setMediaButtonPreferences(buttons)
        }
    }

    private fun seek(current: PlaybackSession, delta: Long): PlaybackCommand.Seek? {
        if (!current.seekable || current.durationMs <= 0 || current.live) return null
        return PlaybackCommand.Seek((current.positionMs + delta).coerceIn(0, current.durationMs))
    }

    private companion object {
        const val SEEK_MS = 10_000L
        val PREVIOUS = SessionCommand("io.shenread.media.previous_episode", Bundle.EMPTY)
        val NEXT = SessionCommand("io.shenread.media.next_episode", Bundle.EMPTY)
        val REWIND = SessionCommand("io.shenread.media.rewind", Bundle.EMPTY)
        val FORWARD = SessionCommand("io.shenread.media.forward", Bundle.EMPTY)

        val previousButton = button(PREVIOUS, "上一集", CommandButton.ICON_PREVIOUS, CommandButton.SLOT_BACK)
        val nextButton = button(NEXT, "下一集", CommandButton.ICON_NEXT, CommandButton.SLOT_FORWARD)
        val rewindButton = button(REWIND, "后退 10 秒", CommandButton.ICON_SKIP_BACK_10, CommandButton.SLOT_BACK)
        val forwardButton = button(FORWARD, "快进 10 秒", CommandButton.ICON_SKIP_FORWARD_10, CommandButton.SLOT_FORWARD)

        fun button(command: SessionCommand, label: String, icon: Int, slot: Int) = CommandButton.Builder(icon)
            .setSessionCommand(command).setDisplayName(label).setSlots(slot).build()
    }
}
