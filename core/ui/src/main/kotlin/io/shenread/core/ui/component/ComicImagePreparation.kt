package io.shenread.core.ui.component

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import io.shenread.core.comic.*
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.settings.ComicBackgroundMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor

/** Processing is view-only. The original file and cache are preserved. */
@Composable
fun ComicImagePreparation(
    data: Any,
    part: ComicPagePart,
    settings: ComicReaderSettings,
    modifier: Modifier = Modifier,
    content: @Composable (ComicPreparedPage) -> Unit,
) {
    val context = LocalContext.current
    var attempt by remember(data) { mutableIntStateOf(0) }
    val pageLoad = LocalComicPageLoad.current
    val prepared by produceState<Result<ComicPreparedPage>?>(
        null,
        data,
        part,
        settings.smartCrop,
        settings.backgroundMode,
        attempt,
        pageLoad,
    ) {
        value = null
        val prepare = suspend { loadComicImage(context, data, part, settings) }
        value = runCatching { if (pageLoad != null) pageLoad.run(prepare) else prepare() }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
        }
    }
    val result = prepared?.getOrNull()
    Box(
        modifier.then(result?.backgroundArgb?.let { Modifier.background(Color(it)) } ?: Modifier),
        contentAlignment = Alignment.Center,
    ) {
        when {
            result != null -> content(result)
            prepared?.isFailure == true -> TextButton(onClick = { attempt++ }) { Text("图片加载失败，点击重试") }
            else -> ShenCircularProgress()
        }
    }
}

private suspend fun loadComicImage(
    context: Context,
    data: Any,
    part: ComicPagePart,
    settings: ComicReaderSettings,
): ComicPreparedPage {
    val request = ImageRequest.Builder(context).data(data).allowHardware(false).build()
    return when (val result = SingletonImageLoader.get(context).execute(request)) {
        is SuccessResult -> withContext(Dispatchers.IO) { prepareComicImage(context, result, part, settings) }
        is ErrorResult -> throw result.throwable
    }
}

private fun prepareComicImage(
    context: Context,
    success: SuccessResult,
    part: ComicPagePart,
    settings: ComicReaderSettings,
): ComicPreparedPage {
    val original = success.image.toBitmap()
    val preview = comicImageRegion(original.width, original.height, part, settings.smartCrop, original::getPixel)
    val source = comicTileSource(context, SingletonImageLoader.get(context), success)
    val dimensions = source?.let { comicSourceDimensions(it) }
    val width = dimensions?.first ?: original.width
    val height = dimensions?.second ?: original.height
    val region = ComicImageRegion(
        if (part == ComicPagePart.RIGHT) width / 2 else floor(preview.left.toDouble() * width / original.width).toInt(),
        floor(preview.top.toDouble() * height / original.height).toInt(),
        if (part ==
            ComicPagePart.LEFT
        ) {
            maxOf(1, width / 2)
        } else {
            ceil(preview.right.toDouble() * width / original.width).toInt()
        },
        ceil(preview.bottom.toDouble() * height / original.height).toInt(),
    )
    val bitmap = Bitmap.createBitmap(original, preview.left, preview.top, preview.width, preview.height)
    val background = if (settings.backgroundMode == ComicBackgroundMode.FOLLOW_PAGE) {
        comicEdgeColor(bitmap.width, bitmap.height, bitmap::getPixel)
    } else {
        null
    }
    return ComicPreparedPage(bitmap, region, width, height, background).also {
        if (source != null && dimensions != null) it.tiles = ComicRegionTiles(source, region)
    }
}

/** Mild contrast enhancement; no generated detail or destructive modification of the scan. */
@Suppress("MagicNumber")
fun comicEnhancementFilter(enabled: Boolean): ColorFilter? = if (enabled) {
    val gain = 1.08f
    val bias = 128f * (1f - gain)
    ColorFilter.colorMatrix(
        ColorMatrix(
            floatArrayOf(
                gain, 0f, 0f, 0f, bias,
                0f, gain, 0f, 0f, bias,
                0f, 0f, gain, 0f, bias,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )
} else {
    null
}
