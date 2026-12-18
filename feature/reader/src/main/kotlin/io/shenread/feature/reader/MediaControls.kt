package io.shenread.feature.reader

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.PlaybackCommand
import io.shenread.core.model.book.PlaybackSession
import io.shenread.feature.reader.media.PlaybackViewModel

private const val SECONDS_PER_MINUTE = 60
private const val MS_PER_MINUTE = 60_000L
private val PLAYBACK_SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private const val SPEED_TOLERANCE = .01f

internal fun playbackTime(ms: Long): String =
    "${ms / MS_PER_MINUTE}:${(ms / 1000 % SECONDS_PER_MINUTE).toString().padStart(2, '0')}"

@Composable
internal fun MediaControls(player: androidx.media3.common.Player?, viewModel: PlaybackViewModel = hiltViewModel()) {
    val state by viewModel.media.collectAsStateWithLifecycle()
    val command: (PlaybackCommand) -> Unit = { viewModel.mediaCommand(state.contentId, it) }
    Text(if (state.live) "直播" else "${playbackTime(state.positionMs)} / ${playbackTime(state.durationMs)}")
    PlaybackProgress(
        fraction = if (state.durationMs > 0) state.positionMs.toFloat() / state.durationMs else 0f,
        onSeek = { command(PlaybackCommand.Seek((it * state.durationMs).toLong())) },
        enabled = player != null && state.seekable && state.durationMs > 0,
    )
    PlaybackNavigation(
        state.playing,
        player != null,
        { command(if (state.playing) PlaybackCommand.Pause else PlaybackCommand.Play) },
        if (state.hasPrevious) {
            { command(PlaybackCommand.Previous) }
        } else {
            null
        },
        if (state.hasNext) {
            { command(PlaybackCommand.Next) }
        } else {
            null
        },
    )
    MediaOptions(player, viewModel)
}

@Composable
internal fun MediaOptions(player: androidx.media3.common.Player?, viewModel: PlaybackViewModel = hiltViewModel()) {
    val state by viewModel.media.collectAsStateWithLifecycle()
    val command: (PlaybackCommand) -> Unit = { viewModel.mediaCommand(state.contentId, it) }
    androidx.compose.foundation.layout.FlowRow {
        MediaBackgroundButton(state, enabled = player != null && state.contentId != null, command = command)
        TextButton(onClick = {
            command(
                PlaybackCommand.Speed(
                    PLAYBACK_SPEEDS.firstOrNull {
                        it > state.speed + SPEED_TOLERANCE
                    } ?: PLAYBACK_SPEEDS.first(),
                ),
            )
        }, enabled = player != null) { Text("${state.speed}x") }
        if (state.video) {
            TextButton(onClick = { command(PlaybackCommand.AudioOnly(!state.audioOnly)) }) {
                Text(if (state.audioOnly) "恢复画面" else "仅听声音")
            }
            LocalVideoWindowActions.current?.let { window ->
                TextButton(onClick = window.enterPictureInPicture, enabled = player != null) { Text("小窗播放") }
            }
        }
        TextButton(onClick = {
            val minutes = when {
                state.stopAtEnd -> 0
                state.remainingSeconds == 0L -> 15
                state.remainingSeconds <= 15 * 60 -> 30
                state.remainingSeconds <= 30 * 60 -> 60
                else -> -1
            }
            command(PlaybackCommand.Timer(minutes))
        }) {
            Text(
                when {
                    state.stopAtEnd -> "本集结束后暂停"
                    state.remainingSeconds > 0 -> "${playbackTime(state.remainingSeconds * 1000)} 后暂停"
                    else -> "定时关闭：未开启"
                },
            )
        }
    }
}

@Composable
internal fun MediaBackgroundButton(
    state: PlaybackSession,
    enabled: Boolean,
    command: (PlaybackCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    TextButton(
        onClick = { command(PlaybackCommand.Background(!state.backgroundPlayback)) },
        modifier = modifier.testTag("media-background-playback").semantics {
            stateDescription = if (state.backgroundPlayback) "已开启" else "已关闭"
        },
        enabled = enabled,
    ) {
        Text(
            when {
                state.backgroundPlayback -> "关闭后台播放"
                state.video -> "后台播放（仅声音）"
                else -> "后台播放"
            },
        )
    }
}
