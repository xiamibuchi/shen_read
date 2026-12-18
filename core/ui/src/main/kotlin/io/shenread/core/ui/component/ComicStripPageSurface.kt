package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.shenread.core.comic.*
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ComicBackgroundMode

/** Both local and online continuous pages use one bounded, subsampling-capable image window. */
@Composable
fun ComicStripPageSurface(
    data: Any,
    description: String,
    settings: ComicReaderSettings,
    callbacks: FixedPageCallbacks,
    modifier: Modifier = Modifier,
    onLongPress: (() -> Unit)? = null,
    part: ComicPagePart = ComicPagePart.WHOLE,
    onImageReady: () -> Unit = {},
) {
    if (part != ComicPagePart.WHOLE || settings.smartCrop ||
        settings.backgroundMode == ComicBackgroundMode.FOLLOW_PAGE
    ) {
        ComicImagePreparation(data, part, settings, modifier) { prepared ->
            LaunchedEffect(prepared.region, prepared.sourceWidth, prepared.sourceHeight, callbacks) {
                callbacks.onViewportMapping(
                    ComicViewportMapping(prepared.region, prepared.sourceWidth, prepared.sourceHeight),
                )
                callbacks.onSourceAspectRatio?.invoke(prepared.sourceWidth.toFloat() / prepared.sourceHeight)
            }
            LaunchedEffect(prepared.region, callbacks) {
                callbacks.onAspectRatio(prepared.region.width.toFloat() / prepared.region.height)
            }
            ComicContinuousImageWindow(
                prepared,
                description,
                settings,
                callbacks,
                Modifier.fillMaxSize(),
                onLongPress,
                onImageReady = onImageReady,
            )
        }
    } else {
        ComicContinuousImageWindow(
            data,
            description,
            settings,
            callbacks,
            modifier,
            onLongPress,
            reportSource = true,
            onImageReady = onImageReady,
        )
    }
}

@Composable
private fun ComicContinuousImageWindow(
    data: Any,
    description: String,
    settings: ComicReaderSettings,
    callbacks: FixedPageCallbacks,
    modifier: Modifier,
    onLongPress: (() -> Unit)?,
    reportSource: Boolean = false,
    onImageReady: () -> Unit,
) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier.clipToBounds()) {
        val visible = callbacks.continuousWindow ?: with(density) {
            val height = maxHeight.coerceAtMost(1024.dp).roundToPx().coerceAtLeast(1)
            ComicPageWindow(0, height, maxHeight.roundToPx().coerceAtLeast(height))
        }
        val window = comicRenderWindow(visible)
        val height = with(density) { window.heightPx.toDp() }
        val width = with(density) { window.widthPx.takeIf { it > 0 }?.toDp() ?: maxWidth }
        val scale = window.pageWidthPx.takeIf { it > 0 }?.toFloat()?.div(window.widthPx.coerceAtLeast(1)) ?: 1f
        LocalPageSurface(
            uri = "continuous:$description",
            description = description,
            initial = null,
            onPosition = { callbacks.onPosition(PageViewport()) },
            modifier = Modifier.offset { IntOffset(window.leftPx, window.topPx) }.size(width, height),
            onAspectRatio = {
                if (reportSource) callbacks.onSourceAspectRatio?.invoke(it)
                callbacks.onAspectRatio(it)
            },
            onTap = {},
            onLongPress = onLongPress,
            imageModel = data,
            colorFilter = comicEnhancementFilter(settings.enhance),
            contentScale = ContentScale.FillWidth,
            controlledViewport = PageViewport(window.centreX, window.centreY, scale),
            onImageReady = {
                callbacks.onPosition(PageViewport())
                onImageReady()
            },
        )
    }
}
