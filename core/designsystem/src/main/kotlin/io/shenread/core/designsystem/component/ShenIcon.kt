package io.shenread.core.designsystem.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenMotion

/** Small, consistent icon family. Navigation has real outline and filled variants. */
enum class ShenIcon {
    SHELF,
    EXPLORE,
    SETTINGS,
    SEARCH,
    FILTER,
    ADD,
    MORE,
    CLOSE,
    BACK,
    TOC,
    AUDIO,
    APPEARANCE,
    BOOKMARK,
    SUN,
    MOON,
    LANDSCAPE,
    PORTRAIT,
    EXPORT,
    BACKUP,
    EDIT,
    UNDO,
    INFO,
    SWAP,
    REFRESH,
    CLOCK,
    PLAY,
    PAUSE,
    PREVIOUS,
    NEXT,
    DOWN,
    SPEED,
    STOP,
    REWIND,
    FAST_FORWARD,
    READ,
    SORT,
    TRANSLATE,
    SELECT_BOX,
    DELETE,
    CHECK,
    EYE,
    EYE_OFF,
    IMAGE,
}

private const val ICON_VIEWPORT_SIZE = 28f

private val outlines = mapOf(
    ShenIcon.SPEED to "M4,23 A12,12 0,1 1,24,23 M14,17 L21,8 M14,17 A2,2 0,1 0,14,21 A2,2 0,1 0,14,17 Z",
    ShenIcon.STOP to "M6,6 L22,6 L22,22 L6,22 Z",
    ShenIcon.REWIND to "M14,5 L3,14 L14,23 Z M25,5 L14,14 L25,23 Z",
    ShenIcon.FAST_FORWARD to "M3,5 L14,14 L3,23 Z M14,5 L25,14 L14,23 Z",
    ShenIcon.READ to "M14,6 Q8,2 2,5 L2,24 Q8,21 14,25 Q20,21 26,24 L26,5 Q20,2 14,6 Z M14,6 L14,25",
    ShenIcon.PLAY to "M9,4 L24,14 L9,24 Z",
    ShenIcon.PAUSE to "M8,4 L8,24 M20,4 L20,24",
    ShenIcon.PREVIOUS to "M5,4 L5,24 M23,4 L9,14 L23,24 Z",
    ShenIcon.NEXT to "M23,4 L23,24 M5,4 L19,14 L5,24 Z",
    ShenIcon.DOWN to "M4,9 L14,19 L24,9",
    ShenIcon.CLOCK to "M14,2 A12,12 0,1 1,14,26 A12,12 0,1 1,14,2 Z M14,7 L14,14 L19,17",
    ShenIcon.SHELF to "M4,3 L8,3 L8,19 L4,19 Z M11,3 L15,3 L15,19 L11,19 Z M17,4 L20,3 L24,18 L21,19 Z M2,22 L25,22",
    ShenIcon.EXPLORE to "M14,2 A12,12 0,1 1,14,26 A12,12 0,1 1,14,2 Z M18,9 L16,16 L9,19 L12,12 Z",
    ShenIcon.SETTINGS to "M14,2 L24,8 L24,20 L14,26 L4,20 L4,8 Z M14,9 A5,5 0,1 1,14,19 A5,5 0,1 1,14,9 Z",
    ShenIcon.SEARCH to "M12,3 A9,9 0,1 1,12,21 A9,9 0,1 1,12,3 Z M19,19 L25,25",
    ShenIcon.FILTER to
        "M3,7 L25,7 M3,14 L25,14 M3,21 L25,21 M9,4 A3,3 0,1 1,9,10 A3,3 0,1 1,9,4 Z M19,11 A3,3 0,1 1,19,17 A3,3 0,1 1,19,11 Z M11,18 A3,3 0,1 1,11,24 A3,3 0,1 1,11,18 Z",
    ShenIcon.SORT to "M4,6 L17,6 M4,13 L14,13 M4,20 L11,20 M21,6 L21,22 M16,17 L21,22 L26,17",
    ShenIcon.ADD to "M14,4 L14,24 M4,14 L24,14",
    ShenIcon.MORE to
        "M5,13 A1,1 0,1 1,5,15 A1,1 0,1 1,5,13 Z M14,13 A1,1 0,1 1,14,15 A1,1 0,1 1,14,13 Z M23,13 A1,1 0,1 1,23,15 A1,1 0,1 1,23,13 Z",
    ShenIcon.CLOSE to "M6,6 L22,22 M22,6 L6,22",
    ShenIcon.BACK to "M18,4 L8,14 L18,24",
    ShenIcon.TOC to "M8,5 L25,5 M8,14 L25,14 M8,23 L25,23 M3,5 L4,5 M3,14 L4,14 M3,23 L4,23",
    ShenIcon.AUDIO to "M4,22 L4,12 A10,10 0,0 1,24,12 L24,22 M4,14 L8,14 L8,24 L4,24 Z M20,14 L24,14 L24,24 L20,24 Z",
    ShenIcon.APPEARANCE to "M2,24 L10,4 L18,24 M5,17 L15,17 M17,24 L22,10 L27,24 M19,19 L25,19",
    ShenIcon.BOOKMARK to "M6,3 L22,3 L22,25 L14,20 L6,25 Z",
    ShenIcon.SUN to
        "M14,8 A6,6 0,1 1,14,20 A6,6 0,1 1,14,8 Z M14,1 L14,4 M14,24 L14,27 M1,14 L4,14 M24,14 L27,14 M5,5 L7,7 M21,21 L23,23 M5,23 L7,21 M21,7 L23,5",
    ShenIcon.MOON to "M23,18 A11,11 0,1 1,10,3 A9,9 0,0 0,23,18 Z",
    ShenIcon.LANDSCAPE to "M3,6 L25,6 L25,22 L3,22 Z M21,13 L21,15",
    ShenIcon.PORTRAIT to "M6,3 L22,3 L22,25 L6,25 Z M13,21 L15,21",
    ShenIcon.EXPORT to "M5,16 L5,24 L23,24 L23,16 M14,3 L14,18 M8,9 L14,3 L20,9",
    ShenIcon.BACKUP to "M4,7 L24,7 L24,12 L4,12 Z M6,12 L6,25 L22,25 L22,12 M11,17 L17,17 M6,3 L22,3",
    ShenIcon.EDIT to "M5,18 L18,5 L23,10 L10,23 L4,24 Z M15,8 L20,13 M18,5 L20,3 L25,8 L23,10",
    ShenIcon.UNDO to "M10,5 L3,12 L10,19 M3,12 L17,12 A7,7 0,0 1,17,26",
    ShenIcon.INFO to "M14,2 A12,12 0,1 1,14,26 A12,12 0,1 1,14,2 Z M14,12 L14,21 M14,7 L14,8",
    ShenIcon.SWAP to "M3,8 L25,8 M19,2 L25,8 L19,14 M25,20 L3,20 M9,14 L3,20 L9,26",
    ShenIcon.REFRESH to "M24,13 A10,10 0,1 0,22,21 M24,4 L24,13 L15,13",
    ShenIcon.TRANSLATE to "M2,7 L16,7 M9,3 L9,7 M13,7 Q12,14 3,19 M5,10 Q8,15 12,17 M13,25 L19,12 L25,25 M15,21 L23,21",
    ShenIcon.SELECT_BOX to
        "M3,10 L3,3 L10,3 M18,3 L25,3 L25,10 M25,18 L25,25 L18,25 M10,25 L3,25 L3,18 M8,14 L12,18 L20,10",
    ShenIcon.DELETE to "M4,7 L24,7 M10,7 L10,3 L18,3 L18,7 M6,7 L8,24 L20,24 L22,7 M11,11 L11,20 M17,11 L17,20",
    ShenIcon.CHECK to "M4,14 L11,21 L24,7",
    ShenIcon.EYE to "M2,14 Q14,-1 26,14 Q14,29 2,14 Z M18,14 A4,4 0,1 1,10,14 A4,4 0,1 1,18,14 Z",
    ShenIcon.EYE_OFF to "M3,3 L25,25 M2,14 Q5,10 8,8 M12,7 Q19,5 26,14 Q24,17 21,19 M17,21 Q9,23 2,14",
    ShenIcon.IMAGE to
        "M3,6 L25,6 L25,22 L3,22 Z M6,19 L11,13 L15,17 L18,13 L22,18 M8,9 A1.5,1.5 0,1 1,8,12 A1.5,1.5 0,1 1,8,9 Z",
)
private val fills = mapOf(
    ShenIcon.SHELF to
        "M3,2 L9,2 L9,20 L3,20 Z M11,2 L17,2 L17,20 L11,20 Z M18,4 L22,3 L27,19 L23,20 Z M2,22 L27,22 L27,25 L2,25 Z",
    ShenIcon.EXPLORE to
        "M14,1 A13,13 0,1 1,14,27 A13,13 0,1 1,14,1 Z M20,8 L11,11 L8,20 L17,17 Z M14,12 A2,2 0,1 0,14,16 A2,2 0,1 0,14,12 Z",
    ShenIcon.SETTINGS to "M14,1 L25,7.5 L25,20.5 L14,27 L3,20.5 L3,7.5 Z M14,8 A6,6 0,1 0,14,20 A6,6 0,1 0,14,8 Z",
)
private val vectors = mutableMapOf<Pair<ShenIcon, Boolean>, ImageVector>()
private val sortLinesVector by lazy {
    buildIconVector("SortLines", "M4,6 L17,6 M4,13 L14,13 M4,20 L11,20", filled = false)
}
private val sortArrowVector by lazy {
    buildIconVector("SortArrow", "M21,6 L21,22 M16,17 L21,22 L26,17", filled = false)
}

private fun buildIconVector(name: String, path: String, filled: Boolean): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, ICON_VIEWPORT_SIZE, ICON_VIEWPORT_SIZE).apply {
        addPath(
            pathData = addPathNodes(path),
            fill = if (filled) SolidColor(Color.Black) else null,
            stroke = if (filled) null else SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            pathFillType = PathFillType.EvenOdd,
        )
    }.build()

@Composable
fun ShenIcon(
    icon: ShenIcon,
    description: String?,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    tint: Color = LocalContentColor.current,
) {
    val solid = filled && icon in fills
    val vector = vectors.getOrPut(icon to solid) {
        buildIconVector(icon.name + solid, (if (solid) fills else outlines).getValue(icon), solid)
    }
    ShenIcon(vector, description, modifier, tint = tint)
}

@Composable
fun ShenIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Icon(imageVector, contentDescription, modifier, tint = tint)
}

@Composable
fun ShenSortOrderIcon(reversed: Boolean, modifier: Modifier = Modifier) {
    val arrowRotation = animateFloatAsState(
        targetValue = if (reversed) 0f else 180f,
        animationSpec = tween(ShenMotion.SortArrowMs),
        label = "Sort arrow",
    )
    Box(modifier, propagateMinConstraints = true) {
        ShenIcon(sortLinesVector, null)
        ShenIcon(sortArrowVector, null, Modifier.matchParentSize().graphicsLayer { rotationX = arrowRotation.value })
    }
}
