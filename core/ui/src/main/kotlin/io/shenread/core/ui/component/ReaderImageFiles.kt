@file:Suppress("MagicNumber")

package io.shenread.core.ui.component

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import io.shenread.core.model.book.ReaderImageInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** Original bytes only. Bounded disk copies do not decode a full-resolution bitmap. */
suspend fun copyReaderImage(input: InputStream, output: OutputStream) {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        require(total <= 128L * 1024 * 1024) { "图片超过 128 MiB，暂不支持单独打开" }
        output.write(buffer, 0, count)
    }
    require(total > 0) { "图片内容为空，请重试" }
}

suspend fun copyReaderImageUri(context: Context, uri: String, target: File): ReaderImageInfo =
    withContext(Dispatchers.IO) {
        val parsed = Uri.parse(uri)
        val input = when (parsed.scheme) {
            "content", "android.resource" -> context.contentResolver.openInputStream(parsed)
            "file" -> File(requireNotNull(parsed.path)).inputStream()
            null -> File(uri).inputStream()
            else -> error("图片来源不可用，请重新打开图书")
        }
        requireNotNull(input) { "图片读取失败，请重试" }.use { source ->
            target.outputStream().use { copyReaderImage(source, it) }
        }
        inspectReaderImage(target, parsed.lastPathSegment.orEmpty())
    }

internal fun inspectReaderImage(file: File, name: String): ReaderImageInfo {
    val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeFile(file.path, options)
    val mime = options.outMimeType ?: error("暂不支持此图片格式，无法读取原图")
    return ReaderImageInfo(safeReaderImageName(name, mime), mime)
}

internal fun safeReaderImageName(name: String, mime: String): String {
    val extension = when (mime) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/svg+xml" -> "svg"
        "image/avif" -> "avif"
        "image/heif", "image/heic" -> "heic"
        "image/bmp", "image/x-ms-bmp" -> "bmp"
        else -> "img"
    }
    val base = name.substringAfterLast('/').substringBeforeLast('.').take(80)
        .map { if (it.isISOControl() || it in "\\/:*?\"<>|") '_' else it }.joinToString("").trim(' ', '.')
    return (base.ifBlank { "书内图片" }) + "." + extension
}

@Suppress("TooGenericExceptionCaught") // Delete only this pending MediaStore row, then propagate the original failure.
internal suspend fun saveReaderImage(context: Context, file: File, info: ReaderImageInfo): Uri =
    withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, safeReaderImageName(info.fileName, info.mimeType))
            put(MediaStore.Images.Media.MIME_TYPE, info.mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ShenRead")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)) {
            "相册不可写，请重试"
        }
        try {
            requireNotNull(resolver.openOutputStream(uri)) { "无法写入相册，请重试" }.use { output ->
                file.inputStream().use { copyReaderImage(it, output) }
            }
            currentCoroutineContext().ensureActive()
            check(
                resolver.update(
                    uri,
                    ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    },
                    null,
                    null,
                ) >
                    0,
            )
            uri
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }
