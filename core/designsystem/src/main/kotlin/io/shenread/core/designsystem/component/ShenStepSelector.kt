package io.shenread.core.designsystem.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val StepTarget = 48.dp
private val TrackInset = 8.dp
private val MinimumStepValueWidth = 56.dp
private val MinimumInlineTrackWidth = 96.dp
private const val REFERENCE_TICKS = 5

/** Discrete drag track and a fixed numeric group with independent targets for single steps. */
@Composable
fun <T> ShenStepSelector(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    startLabel: String,
    endLabel: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    description: String? = null,
    startModifier: Modifier = Modifier,
    endModifier: Modifier = Modifier,
    valueModifier: Modifier = Modifier,
    heading: (@Composable () -> Unit)? = null,
) {
    if (options.isEmpty()) return
    val index = options.indexOf(selected).let { if (it < 0) options.lastIndex / 2 else it }
    var draftIndex by remember(options) { mutableStateOf<Int?>(null) }
    val commit by rememberUpdatedState<(Int) -> Unit> { target ->
        if (enabled && target != index) onSelect(options[target])
    }
    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceAtLeast(1f)
    val measurer = rememberTextMeasurer()
    val valueStyle = MaterialTheme.typography.labelLarge.copy(
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.SemiBold,
    )
    val valueWidth = with(density) {
        val widestValue = options.maxOf { measurer.measure(label(it), valueStyle).size.width }.toDp()
        (widestValue + 12.dp).coerceAtLeast(MinimumStepValueWidth * fontScale)
    }
    val groupWidth = StepTarget * 2 + valueWidth
    val headingWidth = if (heading == null) 0.dp else 104.dp * fontScale
    val gap = 8.dp
    val inlineGaps = if (heading == null) gap else gap * 2
    val value = label(options[draftIndex ?: index])
    val track: @Composable (Modifier) -> Unit = { placement ->
        StepTrack(
            options.size, index, draftIndex ?: index, value, description, enabled,
            placement, { draftIndex = it }, commit,
        )
    }
    val buttons: @Composable () -> Unit = {
        StepValueGroup(
            startLabel, endLabel, value, valueWidth, valueModifier,
            startModifier, endModifier, enabled && index > 0, enabled && index < options.lastIndex,
            { commit(index - 1) }, { commit(index + 1) },
        )
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (maxWidth >= headingWidth + groupWidth + inlineGaps + MinimumInlineTrackWidth) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                if (heading != null) Box(Modifier.width(headingWidth)) { heading() }
                track(Modifier.weight(1f))
                buttons()
            }
        } else {
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).padding(end = gap)) { heading?.invoke() }
                    buttons()
                }
                track(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun StepTrack(
    count: Int,
    index: Int,
    preview: Int,
    value: String,
    description: String?,
    enabled: Boolean,
    modifier: Modifier,
    onPreview: (Int?) -> Unit,
    commit: (Int) -> Unit,
) {
    val density = LocalDensity.current
    val inset = with(density) { TrackInset.toPx() }
    val selectedColor = MaterialTheme.colorScheme.primary
    val railColor = MaterialTheme.colorScheme.outlineVariant
    val tickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .65f)
    val surface = MaterialTheme.colorScheme.surface
    val latestCommit by rememberUpdatedState(commit)
    var dragStep by remember { mutableIntStateOf(index) }
    val track = modifier.height(StepTarget)
        .semantics {
            description?.let { contentDescription = it }
            stateDescription = value
            if (!enabled) disabled()
            if (count > 1) {
                progressBarRangeInfo = ProgressBarRangeInfo(preview.toFloat(), 0f..(count - 1).toFloat(), count - 2)
                if (enabled) {
                    setProgress {
                        latestCommit(it.roundToInt().coerceIn(0, count - 1))
                        true
                    }
                }
            }
        }
        .onKeyEvent { event ->
            if (!enabled || event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val next = when (event.key) {
                Key.DirectionLeft -> index - 1
                Key.DirectionRight -> index + 1
                else -> return@onKeyEvent false
            }
            latestCommit(next.coerceIn(0, count - 1))
            true
        }
        .focusable(enabled)
        .pointerInput(count, enabled, inset) {
            if (enabled) detectTapGestures { latestCommit(stepAt(it.x, size.width.toFloat(), inset, count)) }
        }
        .pointerInput(count, enabled, inset) {
            if (enabled) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragStep = stepAt(it.x, size.width.toFloat(), inset, count)
                        onPreview(dragStep)
                    },
                    onDragEnd = {
                        latestCommit(dragStep)
                        onPreview(null)
                    },
                    onDragCancel = { onPreview(null) },
                    onHorizontalDrag = { change, _ ->
                        dragStep = stepAt(change.position.x, size.width.toFloat(), inset, count)
                        onPreview(dragStep)
                    },
                )
            }
        }
    Canvas(track) {
        val half = inset.coerceAtMost(size.width / 2)
        val span = (size.width - 2 * half).coerceAtLeast(0f)
        val y = size.height / 2
        val last = (count - 1).coerceAtLeast(1)
        val x = half + span * preview / last
        drawLine(railColor, Offset(half, y), Offset(half + span, y), 3.dp.toPx(), StrokeCap.Round)
        if (preview > 0) drawLine(selectedColor, Offset(half, y), Offset(x, y), 3.dp.toPx(), StrokeCap.Round)
        val ticks = count.coerceAtMost(if (count <= 6) 6 else REFERENCE_TICKS)
        repeat(ticks) { tick ->
            val step = (tick.toFloat() * last / (ticks - 1).coerceAtLeast(1)).roundToInt()
            val position = half + span * step / last
            drawLine(tickColor, Offset(position, y + 5.dp.toPx()), Offset(position, y + 9.dp.toPx()))
        }
        drawCircle(surface, 8.dp.toPx(), Offset(x, y))
        drawCircle(selectedColor, 6.dp.toPx(), Offset(x, y))
    }
}

private fun stepAt(x: Float, width: Float, inset: Float, count: Int): Int {
    val span = (width - 2 * inset).coerceAtLeast(1f)
    return (((x - inset) / span).coerceIn(0f, 1f) * (count - 1)).roundToInt()
}

@Composable
private fun StepValueGroup(
    startLabel: String,
    endLabel: String,
    value: String,
    valueWidth: Dp,
    valueModifier: Modifier,
    startModifier: Modifier,
    endModifier: Modifier,
    startEnabled: Boolean,
    endEnabled: Boolean,
    start: () -> Unit,
    end: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Box {
        Box(
            Modifier.matchParentSize().padding(vertical = 6.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, shape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepEndpoint(startLabel, startEnabled, start, startModifier)
            Box(Modifier.width(valueWidth), contentAlignment = Alignment.Center) {
                Text(
                    value,
                    valueModifier,
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            StepEndpoint(endLabel, endEnabled, end, endModifier)
        }
    }
}

@Composable
private fun StepEndpoint(label: String, enabled: Boolean, action: () -> Unit, modifier: Modifier) {
    Box(
        modifier.sizeIn(minWidth = StepTarget, minHeight = StepTarget)
            .clickable(enabled = enabled, role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .45f),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
        )
    }
}
