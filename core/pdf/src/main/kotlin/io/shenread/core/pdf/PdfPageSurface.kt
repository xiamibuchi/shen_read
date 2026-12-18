// Native rendering is serialized on IO. UI errors retain cancellation and release the native session.
@file:Suppress("TooGenericExceptionCaught")

package io.shenread.core.pdf

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.shenread.core.common.flow.throttleLatest
import io.shenread.core.model.book.LocalPage
import io.shenread.core.model.book.PageViewport
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private sealed interface OpenPdf {
    data object Loading : OpenPdf
    data class Ready(val session: PdfSession) : OpenPdf
    data class Error(val message: String) : OpenPdf
}
private data class PdfFrame(val bitmap: Bitmap, val plan: PdfRenderPlan)
private const val RENDER_INTERVAL_MS = 100L
private const val DOUBLE_TAP_ZOOM = 2.5f
private const val PARENT_GESTURE_ZOOM_THRESHOLD = 1.01f
private data class SharedPdf(val path: String, val revision: String, val opened: OpenPdf)
private val LocalPdfDocument = staticCompositionLocalOf<SharedPdf?> { null }

/** The reading host owns one native document, shared by its visible/prefetched pages only. */
@Composable
fun PdfDocumentScope(path: String?, revision: String, content: @Composable () -> Unit) {
    if (path == null) {
        content()
        return
    }
    var retry by remember(path, revision) { mutableIntStateOf(0) }
    val opened by rememberOpenPdf(path, revision, retry, Dispatchers.IO)
    when (val result = opened) {
        is OpenPdf.Error -> PdfError(result.message) { retry++ }
        else -> CompositionLocalProvider(LocalPdfDocument provides SharedPdf(path, revision, result), content = content)
    }
}

@Composable
private fun rememberOpenPdf(
    path: String,
    revision: String,
    retry: Int,
    dispatcher: CoroutineDispatcher,
): State<OpenPdf> = produceState<OpenPdf>(OpenPdf.Loading, path, revision, retry) {
    var session: PdfSession? = null
    try {
        withContext(dispatcher) { PdfEngines.create().open(path).also { session = it } }
        value = OpenPdf.Ready(requireNotNull(session))
        awaitCancellation()
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        value = OpenPdf.Error(error.message ?: "PDF 打开失败")
    } finally {
        withContext(NonCancellable + dispatcher) { session?.close() }
    }
}

/** A bounded viewport raster, re-rendered at the current PDF scale. Never allocates a whole zoomed page. */
@Composable
fun PdfPageSurface(
    path: String,
    page: LocalPage,
    initial: PageViewport?,
    onPosition: (PageViewport) -> Unit,
    modifier: Modifier = Modifier,
    resetKey: Long = 0,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    onAspectRatio: (Float) -> Unit = {},
    allowParentNavigation: Boolean = false,
    initialViewportKey: PageViewport? = null,
) {
    var retry by remember(path) { mutableIntStateOf(0) }
    val shared = LocalPdfDocument.current?.takeIf { it.path == path && it.revision == page.revision }
    val opened = shared?.opened ?: rememberOpenPdf(path, page.revision, retry, dispatcher).value
    Box(modifier, contentAlignment = Alignment.Center) {
        when (val value = opened) {
            OpenPdf.Loading -> CircularProgressIndicator()

            is OpenPdf.Error -> PdfError(value.message) { retry++ }

            is OpenPdf.Ready -> PdfViewport(
                value.session, page, initial, resetKey, onPosition, dispatcher,
                onAspectRatio, allowParentNavigation, initialViewportKey,
            )
        }
    }
}

@Composable
private fun PdfViewport(
    session: PdfSession,
    page: LocalPage,
    initial: PageViewport?,
    resetKey: Long,
    onPosition: (PageViewport) -> Unit,
    dispatcher: CoroutineDispatcher,
    onAspectRatio: (Float) -> Unit,
    allowParentNavigation: Boolean,
    initialViewportKey: PageViewport?,
) {
    var dimensions by remember(session, page.index) { mutableStateOf<PdfPageSize?>(null) }
    var error by remember(session, page.index) { mutableStateOf<String?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var position by remember(session, page.index, resetKey, initialViewportKey) {
        mutableStateOf(initial ?: PageViewport())
    }

    var retry by remember { mutableIntStateOf(0) }
    val callback by rememberUpdatedState(onPosition)
    val aspectCallback by rememberUpdatedState(onAspectRatio)
    LaunchedEffect(session, page.index, retry) {
        try {
            dimensions = withContext(dispatcher) { session.pageSize(page.index) }
            dimensions?.let { aspectCallback(it.width.toFloat() / it.height) }
            error = null
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = failure.message ?: "PDF 页面无法读取"
        }
    }
    val pageSize = dimensions
    val normalized = if (pageSize != null && size.width > 0 && size.height > 0) {
        PdfGeometry.normalize(pageSize, size.width, size.height, position)
    } else {
        null
    }
    val plan = pageSize?.takeIf { size.width > 0 && size.height > 0 }?.let {
        PdfGeometry.plan(it, size.width, size.height, position)
    }
    val frame = PdfRaster(session, page.index, plan, retry, resetKey, dispatcher) { error = it }
    val latestPosition by rememberUpdatedState(normalized.takeIf { frame != null })
    LaunchedEffect(normalized, frame != null) { if (frame != null) normalized?.let { callback(it) } }
    DisposableEffect(session, page.index) { onDispose { latestPosition?.let { callback(it) } } }
    PdfCanvas(
        frame, pageSize, page.index, position, { position = it }, size, { size = it }, resetKey,
        allowParentNavigation,
    )
    if (frame == null && error == null) CircularProgressIndicator()
    error?.let { PdfError(it) { retry++ } }
}

@Composable
private fun PdfError(message: String, retry: () -> Unit) {
    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("PDF 页面加载失败：$message")
        TextButton(onClick = retry) { Text("重试") }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun PdfRaster(
    session: PdfSession,
    index: Int,
    plan: PdfRenderPlan?,
    retry: Int,
    resetKey: Long,
    dispatcher: CoroutineDispatcher,
    onError: (String?) -> Unit,
): PdfFrame? {
    var frame by remember(session, index) { mutableStateOf<PdfFrame?>(null) }
    val latestPlan by rememberUpdatedState(plan)
    val failureCallback by rememberUpdatedState(onError)
    LaunchedEffect(session, index, retry, resetKey) {
        snapshotFlow { latestPlan }
            .filterNotNull().distinctUntilChanged().throttleLatest(RENDER_INTERVAL_MS).collectLatest { plan ->
                var bitmap: Bitmap? = null
                try {
                    val bounded = PdfGeometry.bounded(plan)
                    withContext(dispatcher) { session.render(index, bounded).also { bitmap = it } }
                    frame = PdfFrame(requireNotNull(bitmap), bounded)
                    bitmap = null
                    failureCallback(null)
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    failureCallback(failure.message ?: "PDF 页面渲染失败")
                } finally {
                    // Only un-published frames can be recycled; the UI owns published ones.
                    bitmap?.recycle()
                }
            }
    }
    return frame
}

private fun transformViewport(
    page: PdfPageSize,
    size: IntSize,
    position: PageViewport,
    centroid: Offset,
    pan: Offset,
    zoom: Float,
): PageViewport {
    if (size.width <= 0 || size.height <= 0) return position
    val old = PdfGeometry.normalize(page, size.width, size.height, position)
    val oldPlan = PdfGeometry.plan(page, size.width, size.height, old)
    val nextZoom = (old.zoom * zoom).coerceIn(1f, PdfGeometry.MAX_ZOOM)
    val nextScale = oldPlan.scale * nextZoom / old.zoom
    val pointX = (centroid.x - oldPlan.x) / oldPlan.scale
    val pointY = (centroid.y - oldPlan.y) / oldPlan.scale
    return PdfGeometry.normalize(
        page,
        size.width,
        size.height,
        PageViewport(
            (pointX - (centroid.x + pan.x - size.width / 2f) / nextScale) / page.width,
            (pointY - (centroid.y + pan.y - size.height / 2f) / nextScale) / page.height,
            nextZoom,
        ),
    )
}

@Composable
private fun PdfCanvas(
    frame: PdfFrame?,
    pageSize: PdfPageSize?,
    index: Int,
    position: PageViewport,
    onPosition: (PageViewport) -> Unit,
    size: IntSize,
    onSize: (IntSize) -> Unit,
    resetKey: Long,
    allowParentNavigation: Boolean,
) {
    // Pointer events can arrive several times before recomposition. Accumulate all their deltas.
    var currentPosition by remember(index, resetKey) { mutableStateOf(position) }
    SideEffect { currentPosition = position }
    val callback by rememberUpdatedState(onPosition)
    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        pageSize?.let {
            val next = transformViewport(it, size, currentPosition, centroid, pan, zoom)
            currentPosition = next
            callback(next)
        }
    }
    Canvas(
        Modifier.fillMaxSize().onSizeChanged(onSize)
            .semantics {
                contentDescription = "第 ${index + 1} 页"
                customActions = listOf(
                    CustomAccessibilityAction("放大") {
                        transform(Offset(size.width / 2f, size.height / 2f), Offset.Zero, 2f)
                        true
                    },
                    CustomAccessibilityAction("适合页面") {
                        currentPosition = PageViewport()
                        callback(currentPosition)
                        true
                    },
                )
            }.pointerInput(index, pageSize, size, resetKey, allowParentNavigation) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        val ownsGesture = ownsPdfGesture(
                            allowParentNavigation,
                            currentPosition.zoom,
                            event.changes.count { it.pressed },
                        )
                        if (ownsGesture && event.changes.none { it.isConsumed } && (zoom != 1f || pan != Offset.Zero)) {
                            transform(event.calculateCentroid(), pan, zoom)
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }.pointerInput(index, pageSize, size, resetKey) {
                detectTapGestures(onDoubleTap = { point ->
                    transform(
                        point,
                        Offset.Zero,
                        if (currentPosition.zoom >
                            1f
                        ) {
                            1f / currentPosition.zoom
                        } else {
                            DOUBLE_TAP_ZOOM
                        },
                    )
                })
            },
    ) {
        val current = frame
        val dimensions = pageSize
        if (current != null && dimensions != null && this.size.width > 0 && this.size.height > 0) {
            val target = PdfGeometry.plan(dimensions, this.size.width.toInt(), this.size.height.toInt(), position)
            val ratio = target.scale / current.plan.scale
            val matrix = Matrix().apply {
                setScale(ratio, ratio)
                postTranslate(target.x - current.plan.x * ratio, target.y - current.plan.y * ratio)
            }
            // The raster has an opaque white viewport. Clip to paper so surrounding space
            // can display the reader background without recolouring the original PDF page.
            clipRect(
                target.x,
                target.y,
                target.x + dimensions.width * target.scale,
                target.y + dimensions.height * target.scale,
            ) {
                drawIntoCanvas { it.nativeCanvas.drawBitmap(current.bitmap, matrix, null) }
            }
        }
    }
}

private fun ownsPdfGesture(allowParent: Boolean, zoom: Float, pointers: Int): Boolean =
    !allowParent || zoom > PARENT_GESTURE_ZOOM_THRESHOLD || pointers > 1
