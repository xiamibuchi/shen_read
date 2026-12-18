@file:Suppress("MagicNumber")

package io.shenread.feature.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.FilledTonalButton
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.theme.ShenStyle
import io.shenread.core.designsystem.theme.ShenTheme
import io.shenread.core.model.book.PlaybackCommand
import io.shenread.core.model.book.PlaybackSession
import io.shenread.core.ui.component.ReaderAutoTurnIntervalSelector

@Composable
internal fun BubbleModeIcon(mode: BubbleMode, modifier: Modifier = Modifier) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            val stroke = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            when (mode) {
                BubbleMode.AUTO_TURN -> {
                    drawPath(
                        Path().apply {
                            moveTo(4f, 2f)
                            lineTo(14f, 2f)
                            lineTo(20f, 8f)
                            lineTo(20f, 22f)
                            lineTo(4f, 22f)
                            close()
                            moveTo(14f, 2f)
                            lineTo(14f, 8f)
                            lineTo(20f, 8f)
                        },
                        color,
                        style = stroke,
                    )
                    drawLine(color, Offset(9f, 15f), Offset(15f, 15f), stroke.width, stroke.cap)
                }

                BubbleMode.SPEECH -> {
                    val heights = listOf(2f, 5f, 9f, 5f, 2f)
                    heights.forEachIndexed { index, height ->
                        val x = 3f + index * 4.5f
                        drawLine(color, Offset(x, 12f - height), Offset(x, 12f + height), stroke.width, stroke.cap)
                    }
                }

                BubbleMode.MEDIA -> drawPath(
                    Path().apply {
                        moveTo(6f, 3f)
                        lineTo(21f, 12f)
                        lineTo(6f, 21f)
                        close()
                    },
                    color,
                )
            }
        }
    }
}

@Composable
private fun BubblePanel(
    mode: BubbleMode,
    detail: String?,
    onCollapse: () -> Unit,
    onOpen: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = ShenTheme.colors
    Surface(
        Modifier.width(284.dp).testTag("playback-mini"),
        shape = RoundedCornerShape(ShenStyle.CornerPanel.dp),
        color = colors.surfaceHover,
        contentColor = colors.text,
    ) {
        Column(
            Modifier.padding(ShenStyle.SpaceMd.dp),
            verticalArrangement = Arrangement.spacedBy(ShenStyle.SpaceSm.dp),
        ) {
            BubblePanelHeader(mode, detail, onCollapse, onOpen)
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ShenStyle.SpaceSm.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun BubblePanelHeader(mode: BubbleMode, detail: String?, onCollapse: () -> Unit, onOpen: (() -> Unit)?) {
    val colors = ShenTheme.colors
    Row(Modifier.fillMaxWidth().testTag("playback-panel-header"), verticalAlignment = Alignment.CenterVertically) {
        val open = if (onOpen == null) {
            Modifier
        } else {
            Modifier.clickable(
                onClickLabel = if (mode == BubbleMode.SPEECH) "打开听书页" else "打开播放器",
                onClick = onOpen,
            )
        }
        Row(
            Modifier.weight(1f).heightIn(min = ShenStyle.TouchTarget.dp).then(open),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShenStyle.SpaceSm.dp),
        ) {
            Surface(
                Modifier.size(32.dp),
                shape = RoundedCornerShape(ShenStyle.CornerControl.dp),
                color = colors.primarySoft,
                contentColor = colors.onPrimarySoft,
            ) {
                Box(contentAlignment = Alignment.Center) { BubbleModeIcon(mode, Modifier.size(18.dp)) }
            }
            Column {
                Text(mode.label, style = MaterialTheme.typography.titleMedium)
                if (detail != null) {
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        ShenIconButton(onCollapse) { ShenIcon(ShenIcon.DOWN, "收起控件") }
    }
}

@Composable
internal fun AutoTurnBubblePanel(state: AutoTurnBubbleControls, onCollapse: () -> Unit) {
    val controls = state.controls
    val interval = state.intervalSeconds.value
    BubblePanel(BubbleMode.AUTO_TURN, null, onCollapse) {
        Text("翻页间隔", style = MaterialTheme.typography.labelLarge)
        ReaderAutoTurnIntervalSelector(interval, state.onInterval.value)
        AutoTurnTimerMenu(controls)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ShenStyle.SpaceSm.dp)) {
            val paused = controls.pausedByUser
            Button(
                onClick = controls::toggleAutoTurnPause,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = ShenStyle.SpaceSm.dp),
            ) {
                ShenIcon(
                    if (paused) ShenIcon.PLAY else ShenIcon.PAUSE,
                    if (paused) "继续自动翻页" else "暂停自动翻页",
                    Modifier.size(16.dp),
                )
                Spacer(Modifier.width(ShenStyle.SpaceXs.dp))
                Text(if (paused) "继续" else "暂停")
            }
            TextButton(onClick = controls::stopAutoTurn, modifier = Modifier.weight(1f)) { Text("关闭") }
        }
    }
}

@Composable
private fun AutoTurnTimerMenu(controls: ReaderPageTurnControls) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ShenStyle.SpaceSm.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("定时停止", style = MaterialTheme.typography.labelLarge)
            if (controls.timerRemainingMinutes > 0) {
                Text(
                    "剩余 ${autoTurnRemainingLabel(controls.timerRemainingMinutes)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = ShenTheme.colors.textSecondary,
                )
            }
        }
        Box {
            FilledTonalButton(
                onClick = { expanded = true },
                modifier = Modifier.testTag("auto-turn-timer-select"),
                contentPadding = PaddingValues(horizontal = ShenStyle.SpaceMd.dp),
            ) {
                Text(autoTurnTimerLabel(controls.stopAfterMinutes))
                Spacer(Modifier.width(ShenStyle.SpaceSm.dp))
                ShenIcon(ShenIcon.DOWN, null, Modifier.size(14.dp))
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.testTag("auto-turn-timer-menu"),
            ) {
                AUTO_TURN_TIMER_OPTIONS.forEach { minutes ->
                    ShenDropdownMenuItem(
                        text = { Text(autoTurnTimerLabel(minutes)) },
                        onClick = {
                            controls.setStopTimer(minutes)
                            expanded = false
                        },
                        trailingIcon = if (controls.stopAfterMinutes == minutes) {
                            { ShenIcon(ShenIcon.CHECK, "已选择") }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlaybackBubblePanel(
    state: PlaybackSession,
    mode: BubbleMode,
    onOpen: () -> Unit,
    onCollapse: () -> Unit,
    onCommand: (PlaybackCommand) -> Unit,
) {
    val speech = mode == BubbleMode.SPEECH
    val detail = state.error ?: state.title.ifBlank { if (state.loading) "正在加载…" else mode.label }
    BubblePanel(mode, detail, onCollapse, onOpen) {
        if (speech && state.subtitle.isNotBlank() && state.subtitle != state.title && state.error == null) {
            Text(
                state.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = ShenTheme.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BubblePlaybackProgress(state, speech, onCommand)
        BubblePlaybackControls(state, speech, onCommand)
    }
}

@Composable
private fun BubblePlaybackControls(state: PlaybackSession, speech: Boolean, onCommand: (PlaybackCommand) -> Unit) {
    val showSkip = speech || state.hasPrevious || state.hasNext
    val toggleLabel = when {
        speech && state.playing -> "暂停朗读"
        speech -> "继续朗读"
        state.playing -> "暂停播放"
        else -> "继续播放"
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showSkip) BubbleSkipButton(state, speech, forward = false, onCommand)
        BubbleToggle(
            state.playing,
            toggleLabel,
            onToggle = { onCommand(if (state.playing) PlaybackCommand.Pause else PlaybackCommand.Play) },
        )
        if (showSkip) BubbleSkipButton(state, speech, forward = true, onCommand)
        val stopLabel = if (speech) "停止播放" else "结束后台播放"
        TextButton(
            onClick = { onCommand(PlaybackCommand.Stop) },
            modifier = Modifier.semantics { contentDescription = stopLabel },
        ) { Text("停止") }
    }
}

@Composable
private fun BubbleSkipButton(
    state: PlaybackSession,
    speech: Boolean,
    forward: Boolean,
    onCommand: (PlaybackCommand) -> Unit,
) {
    val command = when {
        speech && forward -> PlaybackCommand.NextSentence
        speech -> PlaybackCommand.PreviousSentence
        forward -> PlaybackCommand.Next
        else -> PlaybackCommand.Previous
    }
    val enabled = when {
        speech -> state.seekable
        forward -> state.hasNext
        else -> state.hasPrevious
    }
    val label = when {
        speech && forward -> "下一句"
        speech -> "上一句"
        forward -> "下一集"
        else -> "上一集"
    }
    ShenIconButton(onClick = { onCommand(command) }, enabled = enabled) {
        ShenIcon(if (forward) ShenIcon.NEXT else ShenIcon.PREVIOUS, label)
    }
}

@Composable
private fun BubblePlaybackProgress(state: PlaybackSession, speech: Boolean, onCommand: (PlaybackCommand) -> Unit) {
    when {
        state.loading -> ShenLinearProgress(Modifier.fillMaxWidth())

        speech -> state.textFraction?.let { fraction ->
            ShenLinearProgress(progress = { fraction.coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
        }

        state.live -> Text("直播", style = MaterialTheme.typography.labelSmall)

        state.durationMs > 0 -> {
            Text(
                "${playbackTime(state.positionMs)} / ${playbackTime(state.durationMs)}",
                style = MaterialTheme.typography.labelSmall,
            )
            val fraction = (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
            if (state.seekable) {
                PlaybackProgress(fraction, true, { onCommand(PlaybackCommand.Seek((it * state.durationMs).toLong())) })
            } else {
                ShenLinearProgress(progress = { fraction }, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun BubbleToggle(playing: Boolean, label: String, onToggle: () -> Unit) {
    val colors = ShenTheme.colors
    ShenIconButton(onToggle) {
        Box(
            Modifier.size(34.dp).background(colors.primary, RoundedCornerShape(ShenStyle.CornerControl.dp)),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalContentColor provides colors.onPrimary) {
                ShenIcon(if (playing) ShenIcon.PAUSE else ShenIcon.PLAY, label, Modifier.size(20.dp))
            }
        }
    }
}
