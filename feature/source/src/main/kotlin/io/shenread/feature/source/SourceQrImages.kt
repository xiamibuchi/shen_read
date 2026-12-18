package io.shenread.feature.source

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

/** Image decoding is bounded before allocating pixels; scanning never sends the image off-device. */
internal object SourceQrImages {
    private const val MAX_IMAGE_SIDE = 32768
    private const val DECODE_SIDE = 2048
    private const val SHARE_RETENTION_MS = 24 * 60 * 60 * 1000L

    fun bitmap(text: String): Bitmap {
        val matrix = SourceQrCodec.encode(text)
        val pixels = IntArray(matrix.width * matrix.height) { index ->
            if (matrix[index % matrix.width, index / matrix.width]) {
                android.graphics.Color.BLACK
            } else {
                android.graphics.Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    }

    fun decode(context: Context, uri: Uri): List<String> {
        val image = load(context, uri)
        return try {
            newQrReader().read(image, Rect(0, 0, image.width, image.height), 0)
                .mapNotNull { result -> result.text?.takeIf(String::isNotBlank) }
                .distinct()
        } finally {
            image.recycle()
        }
    }

    private fun load(context: Context, uri: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth in 1..MAX_IMAGE_SIDE && bounds.outHeight in 1..MAX_IMAGE_SIDE) {
            "无法读取图片或图片尺寸过大，请选择清晰的二维码图片"
        }
        var sample = 1
        while (bounds.outWidth / sample > DECODE_SIDE || bounds.outHeight / sample > DECODE_SIDE) sample *= 2
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error("无法读取图片，请重新选择")
    }

    fun save(context: Context, uri: Uri, image: Bitmap) {
        context.contentResolver.openOutputStream(uri)?.use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) { "二维码图片写入失败，请重试" }
        } ?: error("无法写入所选位置，请更换保存位置")
    }

    fun shareUri(context: Context, image: Bitmap): Uri {
        val folder = File(context.cacheDir, "source-qr").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - SHARE_RETENTION_MS
        folder.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
        val target = File(folder, UUID.randomUUID().toString() + ".png")
        target.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) { "二维码图片生成失败，请重试" } }
        return FileProvider.getUriForFile(context, context.packageName + ".download-files", target)
    }
}
