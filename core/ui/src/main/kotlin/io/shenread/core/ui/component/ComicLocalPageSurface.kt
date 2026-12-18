package io.shenread.core.ui.component

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.shenread.core.comic.*
import io.shenread.core.model.settings.ComicBackgroundMode
import io.shenread.core.model.settings.isContinuous

@Composable
fun ComicLocalPageSurface(
    uri: String,
    description: String,
    page: ComicPage,
    settings: ComicReaderSettings,
    callbacks: FixedPageCallbacks,
    modifier: Modifier = Modifier,
    onOpenImage: (() -> Unit)? = null,
) {
    if (settings.layout.isContinuous) {
        var showingImage by remember(uri) { mutableStateOf(false) }
        if (showingImage) {
            val context = androidx.compose.ui.platform.LocalContext.current
            ReaderImageActions(uri, description, { copyReaderImageUri(context, uri, it) }) { showingImage = false }
        }
        ComicStripPageSurface(
            uri,
            description,
            settings,
            callbacks,
            modifier,
            onLongPress = onOpenImage ?: {
                showingImage = true
            },
            part = page.part,
        )
        return
    }
    val processed = page.part != ComicPagePart.WHOLE || settings.smartCrop ||
        settings.backgroundMode == ComicBackgroundMode.FOLLOW_PAGE
    if (processed) {
        ComicImagePreparation(uri, page.part, settings, modifier) { prepared ->
            val cropped = remember(prepared, page.part, callbacks) {
                prepared.croppedCallbacks(page.part, callbacks)
            }
            LaunchedEffect(prepared.region, prepared.sourceWidth, prepared.sourceHeight, callbacks) {
                callbacks.onViewportMapping(
                    ComicViewportMapping(prepared.region, prepared.sourceWidth, prepared.sourceHeight),
                )
                callbacks.onSourceAspectRatio?.invoke(prepared.sourceWidth.toFloat() / prepared.sourceHeight)
                callbacks.onAspectRatio(prepared.region.width.toFloat() / prepared.region.height)
            }
            LocalPageSurface(
                uri,
                description,
                cropped.initialViewport,
                cropped.onPosition,
                Modifier.fillMaxSize(),
                onTap = {},
                onLongPress = onOpenImage,
                imageModel = prepared,
                colorFilter = comicEnhancementFilter(settings.enhance),
                comicGestures = true,
                onZoomChanged = cropped.onZoom,
                onPanLockChanged = cropped.onPanLock,
                viewportCallbacks = callbacks,
            )
        }
    } else {
        LocalPageSurface(
            uri,
            description,
            callbacks.initialViewport,
            callbacks.onPosition,
            modifier,
            onAspectRatio = {
                callbacks.onSourceAspectRatio?.invoke(it)
                callbacks.onAspectRatio(it)
            },
            onTap = {},
            onLongPress = onOpenImage,
            colorFilter = comicEnhancementFilter(settings.enhance),
            comicGestures = true,
            onZoomChanged = callbacks.onZoom,
            onPanLockChanged = callbacks.onPanLock,
            viewportCallbacks = callbacks,
        )
    }
}
