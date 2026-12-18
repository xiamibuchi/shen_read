@file:Suppress("MagicNumber")

package io.shenread.core.ui.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import io.shenread.core.comic.ComicWebtoonIndex
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.PageViewport

/**
 * Renders one local comic page as bounded Webtoon bands.
 *
 * The outer reader keeps these page items lazy, while each item only draws its own bands. This
 * gives local archives the same zero-gap, long-strip presentation as online comics without ever
 * allocating a chapter-sized bitmap.
 */
@Composable
fun LocalWebtoonPageSurface(
    uri: String,
    description: String,
    onAspectRatio: (Float) -> Unit,
    modifier: Modifier = Modifier,
    imageModel: Any = uri,
    colorFilter: ColorFilter? = null,
    onPosition: (PageViewport) -> Unit = {},
    onLongPress: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var attempt by remember(imageModel) { mutableIntStateOf(0) }
    val painter = rememberAsyncImagePainter(
        model = remember(imageModel, attempt) { ImageRequest.Builder(context).data(imageModel).build() },
    )
    val painterState by painter.state.collectAsState()
    BoxWithConstraints(modifier) {
        val intrinsic = painter.intrinsicSize
        val imageWidth = intrinsic.width.takeIf { it.isFinite() && it > 0f }
        val imageHeight = intrinsic.height.takeIf { it.isFinite() && it > 0f }
        val widthPx = with(density) { maxWidth.toPx() }
        LaunchedEffect(imageWidth, imageHeight) {
            if (imageWidth != null && imageHeight != null) {
                onAspectRatio((imageWidth / imageHeight).coerceAtLeast(0.01f))
            }
        }
        val totalHeightPx = if (imageWidth != null && imageHeight != null && widthPx > 0f) {
            (widthPx * imageHeight / imageWidth).toInt().coerceAtLeast(1)
        } else {
            0
        }
        LaunchedEffect(painterState, totalHeightPx) {
            if (painterState is AsyncImagePainter.State.Success && totalHeightPx > 0) onPosition(PageViewport())
        }
        when (painterState) {
            is AsyncImagePainter.State.Success -> if (totalHeightPx > 0 && imageWidth != null) {
                val index = remember(totalHeightPx) {
                    ComicWebtoonIndex.fromPageHeights(listOf(totalHeightPx))
                }
                Column(
                    Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                        contentDescription = description
                    },
                ) {
                    index.bands.forEach { band ->
                        val height = with(density) { band.heightPx.toDp() }
                        Canvas(webtoonBandModifier(height, onLongPress)) {
                            withTransform({ translate(top = -band.pageOffsetPx.toFloat()) }) {
                                with(painter) {
                                    draw(Size(widthPx, totalHeightPx.toFloat()), colorFilter = colorFilter)
                                }
                            }
                        }
                    }
                }
            } else {
                ShenCircularProgress(Modifier.padding(24.dp))
            }

            is AsyncImagePainter.State.Loading,
            is AsyncImagePainter.State.Empty,
            -> ShenCircularProgress(Modifier.padding(24.dp))

            is AsyncImagePainter.State.Error -> TextButton(onClick = {
                attempt++
                painter.restart()
            }) {
                Text("$description 加载失败，点击重试")
            }
        }
    }
}

private fun webtoonBandModifier(height: Dp, onLongPress: (() -> Unit)?): Modifier {
    val modifier = Modifier.fillMaxWidth().height(height).clipToBounds()
    return if (onLongPress == null) modifier else modifier.readerImageLongPress(onLongPress)
}
