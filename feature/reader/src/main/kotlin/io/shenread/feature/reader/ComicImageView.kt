package io.shenread.feature.reader

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.shenread.core.comic.*
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ComicBackgroundMode
import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.ui.component.*

/** Online and local paged comics share image decoding, zoom gestures and original-image coordinates. */
@Composable
internal fun ComicImageView(
    url: String,
    number: Int,
    bookId: BookId,
    modifier: Modifier = Modifier.fillMaxSize(),
    settings: ComicReaderSettings = ComicReaderSettings(),
    part: ComicPagePart = ComicPagePart.WHOLE,
    callbacks: FixedPageCallbacks? = null,
    onOpenImage: () -> Unit,
) {
    val model = BookImageRequest(url, bookId = bookId, isCover = false)
    val processed = part != ComicPagePart.WHOLE || settings.smartCrop ||
        settings.backgroundMode == ComicBackgroundMode.FOLLOW_PAGE
    if (processed) {
        ComicImagePreparation(model, part, settings, modifier) { prepared ->
            LaunchedEffect(prepared.region, prepared.sourceWidth, prepared.sourceHeight, callbacks) {
                callbacks?.onViewportMapping?.invoke(
                    ComicViewportMapping(prepared.region, prepared.sourceWidth, prepared.sourceHeight),
                )
                callbacks?.onSourceAspectRatio?.invoke(prepared.sourceWidth.toFloat() / prepared.sourceHeight)
                callbacks?.onAspectRatio?.invoke(prepared.region.width.toFloat() / prepared.region.height)
            }
            val cropped = remember(prepared, part, callbacks) { callbacks?.let { prepared.croppedCallbacks(part, it) } }
            OnlineComicSurface(
                url,
                number,
                prepared,
                settings,
                cropped,
                Modifier.fillMaxSize(),
                onOpenImage,
                viewportCallbacks = callbacks,
            )
        }
    } else {
        OnlineComicSurface(
            url,
            number,
            model,
            settings,
            callbacks,
            modifier,
            onOpenImage,
        )
    }
}

@Composable
private fun OnlineComicSurface(
    url: String,
    number: Int,
    model: Any,
    settings: ComicReaderSettings,
    callbacks: FixedPageCallbacks?,
    modifier: Modifier,
    openImage: () -> Unit,
    viewportCallbacks: FixedPageCallbacks? = callbacks,
) {
    LocalPageSurface(
        uri = url,
        description = "第 $number 张",
        initial = callbacks?.initialViewport,
        onPosition = { callbacks?.onPosition?.invoke(it) },
        modifier = modifier,
        imageModel = model,
        colorFilter = comicEnhancementFilter(settings.enhance),
        onTap = {},
        onLongPress = openImage,
        comicGestures = true,
        onZoomChanged = { callbacks?.onZoom?.invoke(it) },
        onPanLockChanged = { callbacks?.onPanLock?.invoke(it) },
        viewportCallbacks = viewportCallbacks,
        onAspectRatio = { ratio ->
            if (model !is ComicPreparedPage) {
                callbacks?.onSourceAspectRatio?.invoke(ratio)
                callbacks?.onAspectRatio?.invoke(ratio)
            }
        },
    )
}
