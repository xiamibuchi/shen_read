package io.shenread.feature.reader

import android.os.Build
import android.view.RoundedCorner
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenMotion
import io.shenread.core.designsystem.theme.ShenStyle
import io.shenread.core.designsystem.theme.ShenTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val BubbleTouchSize = 48.dp
private val BubbleSize = 36.dp
private val BubbleMargin = 8.dp
private val BubbleIconSize = 22.dp
private val BubbleTuckDistance = 23.dp
private const val BUBBLE_TILT = 12f
private const val BUBBLE_IDLE_MS = 4_000L

internal enum class BubbleMode(val label: String) {
    AUTO_TURN("自动翻页"),
    SPEECH("朗读"),
    MEDIA("后台播放"),
}

@Stable
internal class PlaybackBubblePosition(onLeft: Boolean = false, heightFraction: Float = 1f) {
    var onLeft by mutableStateOf(onLeft)
    var heightFraction by mutableFloatStateOf(heightFraction)

    fun offset(travel: Offset) = Offset(if (onLeft) 0f else travel.x, travel.y * heightFraction)

    fun moveActions() = listOf(
        CustomAccessibilityAction(if (onLeft) "移到右侧" else "移到左侧") {
            onLeft = !onLeft
            true
        },
        CustomAccessibilityAction("移到顶部") {
            heightFraction = 0f
            true
        },
        CustomAccessibilityAction("移到底部") {
            heightFraction = 1f
            true
        },
    )

    companion object {
        val Saver = listSaver<PlaybackBubblePosition, Any>(
            save = { listOf(it.onLeft, it.heightFraction) },
            restore = { PlaybackBubblePosition(it[0] as Boolean, it[1] as Float) },
        )
    }
}

@Composable
internal fun PlaybackBubble(
    mode: BubbleMode,
    position: PlaybackBubblePosition,
    navigationPadding: PaddingValues,
    panel: @Composable (collapse: () -> Unit) -> Unit,
) {
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val gestures = WindowInsets.systemGestures.asPaddingValues()
    val corners = bubbleCornerPadding()
    val direction = LocalLayoutDirection.current
    val padding = PaddingValues(
        start = maxOf(safe.calculateStartPadding(direction), navigationPadding.calculateStartPadding(direction)),
        top = maxOf(
            safe.calculateTopPadding(),
            navigationPadding.calculateTopPadding(),
            gestures.calculateTopPadding(),
            corners.first,
        ),
        end = maxOf(safe.calculateEndPadding(direction), navigationPadding.calculateEndPadding(direction)),
        bottom = maxOf(
            safe.calculateBottomPadding(),
            navigationPadding.calculateBottomPadding(),
            gestures.calculateBottomPadding(),
            corners.second,
        ),
    )
    BoxWithConstraints(Modifier.fillMaxSize().padding(padding).padding(vertical = BubbleMargin).clipToBounds()) {
        if (maxWidth < BubbleTouchSize || maxHeight < BubbleTouchSize) return@BoxWithConstraints
        val bubblePx = with(LocalDensity.current) { BubbleTouchSize.toPx() }
        val travel = Offset(
            (constraints.maxWidth - bubblePx).coerceAtLeast(0f),
            (constraints.maxHeight - bubblePx).coerceAtLeast(0f),
        )
        var expanded by remember { mutableStateOf(false) }
        BackHandler(expanded) { expanded = false }
        if (expanded) {
            Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { expanded = false } })
            PlaybackPanelHost(position) { panel { expanded = false } }
        } else {
            CollapsedPlaybackBubble(mode, position, travel) { expanded = true }
        }
    }
}

@Composable
private fun bubbleCornerPadding(): Pair<Dp, Dp> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0.dp to 0.dp
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    return remember(view, configuration, density) {
        val insets = view.context.getSystemService(WindowManager::class.java)?.currentWindowMetrics?.windowInsets
        with(density) {
            fun Int.radius() = insets?.getRoundedCorner(this)?.radius ?: 0
            maxOf(RoundedCorner.POSITION_TOP_LEFT.radius(), RoundedCorner.POSITION_TOP_RIGHT.radius()).toDp() to
                maxOf(RoundedCorner.POSITION_BOTTOM_LEFT.radius(), RoundedCorner.POSITION_BOTTOM_RIGHT.radius()).toDp()
        }
    }
}

@Composable
private fun CollapsedPlaybackBubble(
    mode: BubbleMode,
    position: PlaybackBubblePosition,
    travel: Offset,
    onExpand: () -> Unit,
) {
    val drag = rememberBubbleDrag(position, travel)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val tucked = rememberBubbleTucked(pressed || focused || drag.offset != null, travel)
    Box(
        Modifier.absoluteOffset {
            (drag.offset ?: position.offset(travel)).let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) }
        }.size(BubbleTouchSize).testTag("playback-bubble")
            .dragBubble(drag)
            .semantics {
                contentDescription = mode.label
                if (tucked) stateDescription = "已贴边收起"
                customActions = position.moveActions()
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClickLabel = "展开${mode.label}控件",
                role = Role.Button,
                onClick = onExpand,
            ),
        contentAlignment = Alignment.Center,
    ) {
        PlaybackBubbleSurface(mode, position.onLeft, tucked, pressed)
    }
}

@Stable
private class PlaybackBubbleDrag(
    private val position: PlaybackBubblePosition,
    private val travel: Offset,
    private val scope: CoroutineScope,
) {
    var offset by mutableStateOf<Offset?>(null)
        private set
    private var horizontalDelta = 0f
    private var snap: Job? = null

    fun start() {
        snap?.cancel()
        offset = offset ?: position.offset(travel)
        horizontalDelta = 0f
    }

    fun move(delta: Offset) {
        horizontalDelta += delta.x
        val moved = requireNotNull(offset) + delta
        offset = Offset(moved.x.coerceIn(0f, travel.x), moved.y.coerceIn(0f, travel.y))
    }

    fun cancel() {
        snap?.cancel()
        offset = null
    }

    fun settle() {
        val dropped = offset ?: return
        if (travel.x > 0f) {
            position.onLeft = dropped.x <= travel.x / 2f
        } else if (horizontalDelta != 0f) {
            position.onLeft = horizontalDelta < 0f
        }
        if (travel.y > 0f) position.heightFraction = dropped.y / travel.y
        snap = scope.launch {
            animate(dropped.x, position.offset(travel).x, animationSpec = tween(ShenMotion.PlayerExitMs)) { x, _ ->
                offset = Offset(x, dropped.y)
            }
            offset = null
        }
    }
}

@Composable
private fun rememberBubbleDrag(position: PlaybackBubblePosition, travel: Offset): PlaybackBubbleDrag {
    val scope = rememberCoroutineScope()
    val drag = remember(position, travel, scope) { PlaybackBubbleDrag(position, travel, scope) }
    DisposableEffect(drag) { onDispose(drag::cancel) }
    return drag
}

private fun Modifier.dragBubble(drag: PlaybackBubbleDrag) = pointerInput(drag) {
    detectDragGestures(
        onDragStart = { drag.start() },
        onDragCancel = drag::cancel,
        onDragEnd = drag::settle,
    ) { change, delta ->
        change.consume()
        drag.move(delta)
    }
}

@Composable
private fun rememberBubbleTucked(interacting: Boolean, travel: Offset): Boolean {
    var tucked by remember { mutableStateOf(false) }
    LaunchedEffect(interacting, travel) {
        tucked = false
        if (!interacting) {
            delay(BUBBLE_IDLE_MS)
            tucked = true
        }
    }
    return tucked && !interacting
}

@Composable
private fun PlaybackBubbleSurface(mode: BubbleMode, onLeft: Boolean, tucked: Boolean, pressed: Boolean) {
    val fraction by animateFloatAsState(
        if (tucked) 1f else 0f,
        tween(ShenMotion.PlayerExitMs),
        label = "playback-bubble-tuck",
    )
    val colors = ShenTheme.colors
    val direction = if (onLeft) -1 else 1
    Surface(
        Modifier.size(BubbleSize).graphicsLayer { translationX = BubbleTuckDistance.toPx() * fraction * direction },
        shape = RoundedCornerShape(ShenStyle.CornerControl.dp),
        color = if (pressed) colors.secondaryPressed else colors.primarySoft,
        contentColor = colors.onPrimarySoft,
    ) {
        Box(contentAlignment = Alignment.Center) {
            BubbleModeIcon(
                mode,
                Modifier.size(BubbleIconSize).graphicsLayer {
                    translationX = if (mode == BubbleMode.MEDIA && !onLeft) -2.dp.toPx() * fraction else 0f
                    rotationZ = direction * BUBBLE_TILT * fraction
                },
            )
        }
    }
}

@Composable
private fun PlaybackPanelHost(position: PlaybackBubblePosition, content: @Composable () -> Unit) {
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(reveal) { reveal.animateTo(1f, tween(ShenMotion.PlayerExitMs)) }
    Layout(content, Modifier.fillMaxSize().padding(horizontal = BubbleMargin)) { measurables, limits ->
        val panel = measurables.single().measure(limits.copy(minWidth = 0, minHeight = 0))
        val travel = Offset((limits.maxWidth - panel.width).toFloat(), (limits.maxHeight - panel.height).toFloat())
        val slide = BubbleMargin.toPx() * if (position.onLeft) -1 else 1
        layout(limits.maxWidth, limits.maxHeight) {
            val offset = position.offset(travel)
            panel.placeWithLayer(offset.x.roundToInt(), offset.y.roundToInt()) {
                translationX = (1f - reveal.value) * slide
                alpha = reveal.value
            }
        }
    }
}
