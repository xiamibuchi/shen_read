package io.shenread.feature.reader

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.feature.reader.media.BookMediaService

data class VideoWindowActions(val enterPictureInPicture: () -> Unit)
val LocalVideoWindowActions = staticCompositionLocalOf<VideoWindowActions?> { null }

/** The activity's PiP surface borrows the existing service player; it never creates another decoder. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun PlaybackPictureInPicture() {
    val playback by BookMediaService.playback.collectAsStateWithLifecycle()
    AndroidView(
        factory = { androidx.media3.ui.PlayerView(it).apply { useController = false } },
        update = { it.player = playback.player },
        onRelease = { it.player = null },
        modifier = Modifier.fillMaxSize(),
    )
}
