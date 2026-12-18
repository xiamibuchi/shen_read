package io.shenread.feature.reader

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.model.book.PlaybackCommand
import io.shenread.core.model.book.PlaybackKind
import io.shenread.core.model.book.PlaybackSession
import io.shenread.feature.reader.media.PlaybackViewModel

@Composable
fun PlaybackControlsHost(
    readerOwner: LifecycleOwner?,
    onOpen: (String) -> Unit,
    navigationPadding: PaddingValues = PaddingValues(0.dp),
    viewModel: PlaybackViewModel = hiltViewModel(),
    content: @Composable () -> Unit,
) {
    val state by viewModel.session.collectAsStateWithLifecycle()
    PlaybackControlsOverlay(readerOwner, state, navigationPadding, onOpen, viewModel::command, content)
}

@Composable
internal fun PlaybackControlsOverlay(
    readerOwner: LifecycleOwner?,
    state: PlaybackSession,
    navigationPadding: PaddingValues = PaddingValues(0.dp),
    onOpen: (String) -> Unit = {},
    onCommand: (PlaybackKind, String, PlaybackCommand) -> Unit = { _, _, _ -> },
    content: @Composable () -> Unit,
) {
    val registry = remember { ReaderPlaybackControls() }
    val position = rememberSaveable(saver = PlaybackBubblePosition.Saver) { PlaybackBubblePosition() }

    LaunchedEffect(readerOwner) {
        registry.autoTurn.forEach { (owner, turn) ->
            if (owner != readerOwner) turn.controls.stopAutoTurn()
        }
    }

    CompositionLocalProvider(LocalReaderPlaybackControls provides registry, content = content)
    val speechPlayer = registry.speechPlayer[readerOwner]
    if (speechPlayer?.visible?.value == true) return
    val autoTurn = registry.autoTurn[readerOwner]?.takeIf { it.controls.autoTurn }
    if (autoTurn != null) {
        key(autoTurn.controls) {
            PlaybackBubble(BubbleMode.AUTO_TURN, position, navigationPadding) { collapse ->
                AutoTurnBubblePanel(autoTurn, collapse)
            }
        }
        return
    }

    val kind = state.kind ?: return
    val id = state.contentId?.takeUnless { kind == PlaybackKind.MEDIA && !state.backgroundPlayback } ?: return
    val mode = if (kind == PlaybackKind.SPEECH) BubbleMode.SPEECH else BubbleMode.MEDIA
    key(kind, id, state.sourceKey) {
        PlaybackBubble(mode, position, navigationPadding) { collapse ->
            PlaybackBubblePanel(
                state,
                mode,
                onOpen = {
                    collapse()
                    if (mode == BubbleMode.SPEECH && speechPlayer?.bookId == id) {
                        speechPlayer.open.value()
                    } else {
                        onOpen(id)
                    }
                },
                onCollapse = collapse,
                onCommand = { onCommand(kind, id, it) },
            )
        }
    }
}

private val LocalReaderPlaybackControls = staticCompositionLocalOf<ReaderPlaybackControls?> { null }

private class ReaderPlaybackControls {
    val autoTurn = mutableStateMapOf<LifecycleOwner, AutoTurnBubbleControls>()
    val speechPlayer = mutableStateMapOf<LifecycleOwner, SpeechPlayer>()
}

internal class AutoTurnBubbleControls(
    val controls: ReaderPageTurnControls,
    val intervalSeconds: State<Int>,
    val onInterval: State<(Int) -> Unit>,
)

private class SpeechPlayer(val bookId: String, val visible: State<Boolean>, val open: State<() -> Unit>)

@Composable
internal fun RegisterAutoTurnControls(
    controls: ReaderPageTurnControls,
    intervalSeconds: Int,
    onInterval: (Int) -> Unit,
) {
    val registry = LocalReaderPlaybackControls.current ?: return
    val owner = LocalLifecycleOwner.current
    val currentInterval = rememberUpdatedState(intervalSeconds)
    val setInterval = rememberUpdatedState(onInterval)
    DisposableEffect(registry, owner, controls) {
        val registration = AutoTurnBubbleControls(controls, currentInterval, setInterval)
        registry.autoTurn[owner] = registration
        onDispose {
            if (registry.autoTurn[owner] === registration) registry.autoTurn.remove(owner)
        }
    }
}

@Composable
internal fun RegisterSpeechPlayer(bookId: String, visible: Boolean, onOpen: () -> Unit) {
    val registry = LocalReaderPlaybackControls.current ?: return
    val owner = LocalLifecycleOwner.current
    val currentVisibility = rememberUpdatedState(visible)
    val open = rememberUpdatedState(onOpen)
    DisposableEffect(registry, owner, bookId) {
        val registration = SpeechPlayer(bookId, currentVisibility, open)
        registry.speechPlayer[owner] = registration
        onDispose {
            if (registry.speechPlayer[owner] === registration) registry.speechPlayer.remove(owner)
        }
    }
}
