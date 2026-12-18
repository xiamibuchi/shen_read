package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.Slider

/** Shared transport for media and speech; callers supply chapter/episode navigation semantics. */
@Composable
internal fun PlaybackToggle(
    playing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    large: Boolean = false,
    description: String = if (playing) "暂停" else "播放",
) {
    val icon: @Composable () -> Unit = {
        ShenIcon(
            if (playing) ShenIcon.PAUSE else ShenIcon.PLAY,
            description,
            Modifier.size(if (large) 32.dp else 22.dp),
        )
    }
    if (large) {
        FilledIconButton(onClick, modifier.size(64.dp), enabled = enabled, content = icon)
    } else {
        ShenIconButton(onClick, modifier, enabled = enabled, content = icon)
    }
}

@Composable
internal fun PlaybackProgress(
    fraction: Float,
    enabled: Boolean,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var dragging by remember { mutableStateOf(false) }
    var preview by remember { mutableFloatStateOf(0f) }
    Slider(
        value = if (dragging) preview else fraction.coerceIn(0f, 1f),
        enabled = enabled,
        onValueChange = {
            preview = it
            dragging = true
        },
        onValueChangeFinished = {
            if (dragging) onSeek(preview)
            dragging = false
        },
        modifier = modifier,
    )
}

@Composable
internal fun PlaybackNavigation(
    playing: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    previous: (() -> Unit)?,
    next: (() -> Unit)?,
    modifier: Modifier = Modifier,
    previousLabel: String = "上一集",
    nextLabel: String = "下一集",
) {
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (previous != null || next != null) {
            ShenIconButton(onClick = { previous?.invoke() }, enabled = previous != null) {
                ShenIcon(ShenIcon.PREVIOUS, previousLabel)
            }
        }
        PlaybackToggle(playing, onToggle, enabled = enabled, large = true)
        if (previous != null || next != null) {
            ShenIconButton(onClick = { next?.invoke() }, enabled = next != null) {
                ShenIcon(ShenIcon.NEXT, nextLabel)
            }
        }
    }
}
