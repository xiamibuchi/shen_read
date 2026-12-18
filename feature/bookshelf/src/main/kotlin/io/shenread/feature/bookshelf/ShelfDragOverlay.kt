package io.shenread.feature.bookshelf

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

internal data class ShelfDragPreview(
    val entry: ShelfEntry,
    val listMode: Boolean,
    val size: IntSize,
    val books: List<ShelfEntry> = listOf(entry),
    val compact: Boolean = false,
    val titleLines: Int = 2,
    val showAuthor: Boolean = true,
    val showDetails: Boolean = true,
    val showMainBadge: Boolean = true,
    val updating: Boolean = false,
)

internal val LocalShelfDragState = compositionLocalOf<ShelfDragState?> { null }

private const val DRAG_STACK_OFFSET_DP = 3

@Stable
internal class ShelfDragState {
    var preview by mutableStateOf<ShelfDragPreview?>(null)
    var topLeft by mutableStateOf(Offset.Zero)
    var panelBounds by mutableStateOf(Rect.Zero)
    var folderBounds by mutableStateOf(Rect.Zero)
    var shelfBounds by mutableStateOf(Rect.Zero)
    var folderExited by mutableStateOf(false)
    var transferGroup: Long? = null
    var transferPointer = Offset.Zero
    var transferStart: ((List<ShelfEntry>, Long, Offset) -> Unit)? = null
    var transferMove: ((Offset) -> Unit)? = null
    var transferEnd: (() -> Boolean)? = null
    var transferCancel: (() -> Unit)? = null
    var pending by mutableStateOf(false)
    var merging by mutableStateOf(false)
    var settling by mutableStateOf(false)
    var settleTo by mutableStateOf(Offset.Zero)
    var startPosition = Offset.Zero
    var touchSlop = 0f

    fun finish(position: Offset = topLeft) {
        merging = false
        settleTo = position
        settling = true
    }
}

/** Draw outside the lazy viewport (and, for folders, outside the clipped panel). */
@Composable
internal fun ShelfDragOverlay(state: ShelfDragState) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    var available by remember { mutableStateOf(IntSize.Zero) }
    val scale by animateFloatAsState(
        when {
            state.settling -> 1f
            state.merging -> 0.76f
            else -> 1.04f
        },
        label = "shelf-drag-scale",
    )
    LaunchedEffect(state.preview, state.settling, state.settleTo) {
        if (state.preview != null && state.settling) {
            val position = Animatable(state.topLeft, Offset.VectorConverter)
            position.animateTo(state.settleTo, tween(io.shenread.core.designsystem.theme.ShenStyle.MotionNormalMs)) {
                state.topLeft = value
            }
            state.preview = null
            state.settling = false
        }
    }
    Box(
        Modifier.fillMaxSize().onGloballyPositioned {
            origin = it.positionOnScreen()
            available = it.size
        },
    ) {
        state.preview?.let { preview ->
            val density = LocalDensity.current
            val inset = with(density) { 8.dp.toPx() }
            val count = preview.books.size.takeIf { it > 1 }?.toString()
            val badgeDiameter = if (count == null) {
                0.dp
            } else {
                maxOf(
                    24.dp,
                    with(density) { (maxOf(2, count.length) * 7).sp.toDp() } + 10.dp,
                )
            }
            val badgeRadius = with(density) { badgeDiameter.toPx() / 2 }
            val stack = with(density) {
                ((preview.books.size - 1).coerceIn(0, 2) * DRAG_STACK_OFFSET_DP).dp.toPx()
            }
            Box(
                Modifier.offset {
                    val position = state.topLeft - origin
                    // Keep the visual stack readable at edges without changing the pointer's drop target.
                    val marginX = inset + preview.size.width * (scale - 1f) / 2
                    val marginY = inset + preview.size.height * (scale - 1f) / 2
                    val top = marginY + badgeRadius * scale
                    val right = (available.width - preview.size.width - maxOf(stack, badgeRadius) * scale - marginX)
                        .coerceAtLeast(marginX)
                    val bottom = (available.height - preview.size.height - stack - marginY)
                        .coerceAtLeast(top)
                    IntOffset(
                        position.x.coerceIn(marginX, right).roundToInt(),
                        position.y.coerceIn(top, bottom).roundToInt(),
                    )
                }.requiredSize(
                    with(density) {
                        preview.size.width.toDp()
                    },
                    with(density) { preview.size.height.toDp() },
                )
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .testTag("shelf-drag-preview").clearAndSetSemantics {},
            ) {
                ShelfDragCard(preview)
                if (count != null) {
                    Box(
                        Modifier.align(Alignment.TopEnd)
                            .offset(x = badgeDiameter / 2, y = -badgeDiameter / 2)
                            .requiredSize(badgeDiameter)
                            .background(MaterialTheme.colorScheme.primary, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            count,
                            color = MaterialTheme.colorScheme.onPrimary,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.ShelfDragCard(preview: ShelfDragPreview) {
    repeat((preview.books.size - 1).coerceIn(0, 2)) { index ->
        Box(
            Modifier.matchParentSize().offset(
                x = ((index + 1) * DRAG_STACK_OFFSET_DP).dp,
                y = ((index + 1) * DRAG_STACK_OFFSET_DP).dp,
            ).background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.small)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small),
        )
    }
    val entry = preview.entry
    if (entry.group != null) {
        ShelfFolderCard(entry, preview.listMode, false, false, {}, {})
    } else {
        // Scale only the overlay, and hide both selection and menu controls in its noninteractive copy.
        ShelfBookCard(
            entry.book!!,
            preview.listMode,
            true,
            false,
            null,
            {},
            {},
            {},
            hideSelection = true,
            compact = preview.compact,
            titleLines = preview.titleLines,
            showAuthor = preview.showAuthor,
            showDetails = preview.showDetails,
            showMainBadge = preview.showMainBadge,
            showPinned = false,
            updating = preview.updating,
        )
    }
}
