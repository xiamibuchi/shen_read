package io.shenread.core.ui.component

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import io.shenread.core.model.settings.ReaderBackground
import io.shenread.core.model.settings.ReaderImageMode
import io.shenread.core.model.settings.ReaderTexture
import io.shenread.core.model.settings.normalized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** Shared by the reader and preview. No IO or texture generation occurs while drawing. */
@Composable
fun rememberReaderBackgroundPainter(background: ReaderBackground, imagePath: String? = null): Painter {
    val context = LocalContext.current
    remember(context) { ReaderVisualAssets.observe(context) }
    val safe = background.normalized()
    val key = if (safe.imageId != null) imagePath else safe.texture.name
    val loaded by produceState<Pair<String?, Bitmap?>?>(null, key) {
        value = key to withContext(Dispatchers.IO) {
            when {
                safe.imageId != null && imagePath != null -> ReaderVisualAssets.image(imagePath)

                safe.imageId == null && safe.texture != ReaderTexture.NONE -> ReaderVisualAssets.texture(
                    context,
                    safe.texture,
                )

                else -> null
            }
        }
    }
    val bitmap = loaded?.takeIf { it.first == key }?.second
    return remember(safe, bitmap) { ReadingBackgroundPainter(safe, bitmap) }
}

@Composable
fun ReaderBackgroundLayer(background: ReaderBackground, imagePath: String? = null, modifier: Modifier = Modifier) {
    val painter = rememberReaderBackgroundPainter(background, imagePath)
    Canvas(modifier) { with(painter) { draw(size) } }
}

private class ReadingBackgroundPainter(private val background: ReaderBackground, private val bitmap: Bitmap?) :
    Painter() {
    override val intrinsicSize = Size.Unspecified
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        alpha = (background.opacity * MAX_ALPHA).toInt()
    }
    private val shader = bitmap?.let { BitmapShader(it, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
    private val matrix = Matrix()

    override fun DrawScope.onDraw() {
        drawRect(Color(background.backgroundArgb))
        val image = bitmap ?: return
        val mode = if (background.imageId == null) ReaderImageMode.TILE else background.imageMode
        val scale = when (mode) {
            ReaderImageMode.TILE -> density * background.zoom * if (background.imageId == null &&
                background.texture in listOf(ReaderTexture.XUAN, ReaderTexture.PARCHMENT)
            ) {
                BUILTIN_TILE_DP / image.width
            } else {
                1f
            }

            ReaderImageMode.FIT -> min(size.width / image.width, size.height / image.height) * background.zoom

            ReaderImageMode.FILL -> max(size.width / image.width, size.height / image.height) * background.zoom
        }
        val x = (size.width - image.width * scale) * background.cropX
        val y = (size.height - image.height * scale) * background.cropY
        matrix.setScale(scale, scale)
        matrix.postTranslate(x, y)
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.save()
            native.clipRect(0f, 0f, size.width, size.height)
            if (mode == ReaderImageMode.TILE) {
                shader?.setLocalMatrix(matrix)
                paint.shader = shader
                native.drawRect(0f, 0f, size.width, size.height, paint)
            } else {
                paint.shader = null
                native.drawBitmap(image, matrix, paint)
            }
            native.restore()
        }
    }

    private companion object {
        const val MAX_ALPHA = 255
        const val BUILTIN_TILE_DP = 512f
    }
}
