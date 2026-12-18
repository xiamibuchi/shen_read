package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.github.panpf.zoomimage.CoilZoomAsyncImage
import com.github.panpf.zoomimage.CoilZoomState
import com.github.panpf.zoomimage.ZoomImage
import com.github.panpf.zoomimage.compose.zoom.ZoomableState
import com.github.panpf.zoomimage.rememberCoilZoomState
import io.shenread.core.comic.ComicZoomPolicy
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.PageViewport
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull

private const val VIEWPORT_DEBOUNCE_MS = 200L
private const val IMAGE_CENTRE = 0.5f

/** The only public surface for the image engine. SDK state never reaches features or storage. */
@OptIn(FlowPreview::class)
@Composable
fun LocalPageSurface(
    uri: String,
    description: String,
    initial: PageViewport?,
    onPosition: (PageViewport) -> Unit,
    modifier: Modifier = Modifier,
    onReload: (() -> Unit)? = null,
    onAspectRatio: (Float) -> Unit = {},
    onTap: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    imageModel: Any = uri,
    colorFilter: ColorFilter? = null,
    contentScale: ContentScale = ContentScale.Fit,
    controlledViewport: PageViewport? = null,
    comicGestures: Boolean = false,
    onZoomChanged: (Float) -> Unit = {},
    onPanLockChanged: (Boolean) -> Unit = {},
    onImageReady: () -> Unit = {},
    viewportCallbacks: FixedPageCallbacks? = null,
) {
    var showingImage by rememberSaveable(uri) { mutableStateOf(false) }
    if (showingImage) {
        val context = androidx.compose.ui.platform.LocalContext.current
        ReaderImageActions(uri, description, { copyReaderImageUri(context, uri, it) }) { showingImage = false }
    }
    var attempt by remember(uri) { mutableIntStateOf(0) }
    key(uri, imageModel, attempt) {
        val state = rememberCoilZoomState()
        val prepared = imageModel as? ComicPreparedPage
        val zoom = state.zoomable
        val callback by rememberUpdatedState(onPosition)
        val aspectCallback by rememberUpdatedState(onAspectRatio)
        val readyCallback by rememberUpdatedState(onImageReady)
        var loaded by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf(false) }
        var restored by remember { mutableStateOf(false) }
        val size = zoom.contentSize
        val container = zoom.containerSize
        val originalSize = zoom.contentOriginSize
        val resolvedSize = prepared?.let { IntSize(it.region.width, it.region.height) }
            ?: resolvedImageSize(originalSize, size)
        val longPage = comicGestures && ComicZoomPolicy.fitWidth(resolvedSize.width, resolvedSize.height)
        val fit = if (longPage) ContentScale.FillWidth else contentScale
        LaunchedEffect(loaded) { if (loaded) readyCallback() }
        val magnified = zoom.minScale > 0f && ComicZoomPolicy.isZoomed(zoom.transform.scaleX / zoom.minScale)
        SideEffect { configureImageZoom(zoom, controlledViewport, comicGestures, magnified || longPage) }
        LaunchedEffect(longPage, onPanLockChanged) { onPanLockChanged(longPage) }
        LaunchedEffect(resolvedSize, onAspectRatio) {
            if (resolvedSize.width > 0 && resolvedSize.height > 0) {
                aspectCallback(resolvedSize.width.toFloat() / resolvedSize.height)
            }
        }
        LaunchedEffect(prepared) {
            prepared?.let {
                state.subsampling.setRegionDecoders(listOfNotNull(it.tiles?.factory))
                state.subsampling.setImage(it.tiles?.image)
                loaded = true
            }
        }
        fun position(): PageViewport? = imageViewport(
            restored,
            size.width,
            size.height,
            zoom.minScale,
            zoom.contentVisibleRectF.center,
            zoom.transform.scaleX,
        )
        LaunchedEffect(size, container, loaded, controlledViewport, zoom.maxScale) {
            if (loaded && imageMeasured(size.width, size.height) && imageMeasured(container.width, container.height)) {
                val saved =
                    normalizedImagePosition(
                        initialImagePosition(controlledViewport, initial, longPage),
                    )
                zoom.locate(
                    Offset(size.width * saved.x, size.height * saved.y),
                    (zoom.minScale * saved.zoom).coerceIn(zoom.minScale, zoom.maxScale),
                )
                restored = true
            }
        }
        LaunchedEffect(loaded, size, container, onPosition) {
            snapshotFlow { position() }.filterNotNull().debounce(VIEWPORT_DEBOUNCE_MS).collect { callback(it) }
        }
        FixedPageViewportRefresh(viewportCallbacks) { position()?.let { callback(it) } }
        ImageZoomObserver(zoom, loaded, onZoomChanged)
        DisposableEffect(size, container) {
            onDispose { position()?.let { callback(it) } }
        }
        val gestures = imageZoomGestures(zoom, comicGestures && controlledViewport == null, loaded)
        Box(modifier.then(gestures), contentAlignment = Alignment.Center) {
            LocalImageEngine(
                imageModel, description, state, fit, colorFilter,
                Modifier.fillMaxSize().continuousImageCorrection(controlledViewport, zoom),
                { imageAction(loaded, onTap) { showingImage = true } },
                { imageAction(loaded, onLongPress) { showingImage = true } },
                { loaded = true }, { error = true },
            )
            LocalImageLoadingState(loaded, error) { if (onReload != null) onReload() else attempt++ }
        }
    }
}

private fun imageAction(loaded: Boolean, action: (() -> Unit)?, fallback: () -> Unit) {
    if (loaded) (action ?: fallback).invoke()
}

@Composable
private fun LocalImageEngine(
    model: Any,
    description: String,
    state: CoilZoomState,
    contentScale: ContentScale,
    filter: ColorFilter?,
    modifier: Modifier,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onSuccess: () -> Unit,
    onError: () -> Unit,
) {
    if (model is ComicPreparedPage) {
        ZoomImage(
            painter = remember(model) { BitmapPainter(model.bitmap.asImageBitmap()) },
            contentDescription = description,
            modifier = modifier,
            contentScale = contentScale,
            colorFilter = filter,
            zoomState = state,
            onTap = { onTap() },
            onLongPress = { onLongPress() },
        )
    } else {
        CoilZoomAsyncImage(
            model = model,
            colorFilter = filter,
            contentScale = contentScale,
            contentDescription = description,
            modifier = modifier,
            zoomState = state,
            onSuccess = { onSuccess() },
            onError = { onError() },
            onTap = { onTap() },
            onLongPress = { onLongPress() },
        )
    }
}

/** Keep list movement and drawing aligned while the image engine updates its tile viewport. */
private fun Modifier.continuousImageCorrection(viewport: PageViewport?, zoom: ZoomableState): Modifier = graphicsLayer {
    viewport?.let { target ->
        val size = zoom.contentSize
        if (imageMeasured(size.width, size.height) && zoom.transform.scaleX > 0f) {
            val wantedScale = (zoom.minScale * target.zoom).coerceIn(zoom.minScale, zoom.maxScale)
            scaleX = wantedScale / zoom.transform.scaleX
            scaleY = scaleX
            translationX = (zoom.contentVisibleRectF.center.x - size.width * target.x) * wantedScale
            translationY = (zoom.contentVisibleRectF.center.y - size.height * target.y) * wantedScale
        }
    }
}

private fun imageMeasured(width: Int, height: Int): Boolean = width > 0 && height > 0

private fun resolvedImageSize(original: IntSize, fallback: IntSize): IntSize =
    if (imageMeasured(original.width, original.height)) original else fallback

private fun imageViewport(
    restored: Boolean,
    width: Int,
    height: Int,
    minScale: Float,
    centre: Offset,
    scale: Float,
): PageViewport? {
    if (!restored || !imageMeasured(width, height) || minScale <= 0) return null
    return PageViewport(
        (centre.x / width).coerceIn(0f, 1f),
        (centre.y / height).coerceIn(0f, 1f),
        (scale / minScale).coerceAtLeast(1f),
    )
}

private fun normalizedImagePosition(value: PageViewport?): PageViewport {
    val saved = value ?: PageViewport()
    return PageViewport(
        saved.x.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: IMAGE_CENTRE,
        saved.y.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: IMAGE_CENTRE,
        saved.zoom.takeIf { it.isFinite() }?.coerceAtLeast(1f) ?: 1f,
    )
}

@Composable
private fun LocalImageLoadingState(loaded: Boolean, error: Boolean, onRetry: () -> Unit) {
    if (!loaded && !error) ShenCircularProgress()
    if (error) {
        Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("图片加载失败，请重试")
            TextButton(onClick = onRetry) { Text("重试") }
        }
    }
}
