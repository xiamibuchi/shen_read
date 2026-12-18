package io.shenread.core.data.repository

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import io.shenread.core.contracts.repository.WebPageImage
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.LocalPage
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.pdf.PdfEngines
import java.io.ByteArrayOutputStream
import java.io.File

private fun webFixedFormat(origin: String): String? = when (origin) {
    ManagedLocalPublicationRepository.PDF_ORIGIN, ManagedLocalPublicationRepository.AZW4_ORIGIN -> "pdf"

    ManagedLocalPublicationRepository.ORIGIN, ManagedLocalPublicationRepository.CBR_ORIGIN,
    ManagedLocalPublicationRepository.RAR_ORIGIN, ManagedLocalPublicationRepository.SEVEN_ZIP_ORIGIN,
    -> "comic"

    else -> null
}

internal fun Book.webFixedFormat(): String? = webFixedFormat(origin)

internal fun webReadable(origin: String, type: BookType): Boolean = webFixedFormat(origin) != null ||
    (type == BookType.TEXT && (!origin.startsWith("loc_book") || origin in WEB_TEXT_ORIGINS))

internal fun ChapterBody.fixedWebPage(): LocalPage? = when (this) {
    is ChapterBody.Pdf -> localPage
    is ChapterBody.Images -> localPage
    else -> null
}

internal fun LocalPage.webLocator() = ReadingLocator(
    revision,
    index.toLong(),
    index,
    resource = format.resource,
    pageId = id,
    viewport = PageViewport(),
    chapterTitle = "第 ${index + 1} 页",
)

internal fun ChapterBody.toWebPageImage(): WebPageImage = when (this) {
    is ChapterBody.Pdf -> PdfEngines.create().open(path).use {
        it.renderFullPage(localPage.index, WEB_PDF_EDGE).apply { setHasAlpha(false) }.encodeWebPage()
    }

    is ChapterBody.Images -> {
        val uri = Uri.parse(urls.single())
        require(localPage != null && uri.scheme == "file") { "漫画页面无法读取" }
        comicImage(File(requireNotNull(uri.path)))
    }

    else -> error("此格式没有页面图片")
}

private fun comicImage(file: File): WebPageImage {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "漫画图片无法解码" }
    val type = bounds.outMimeType.orEmpty()
    val pixels = bounds.outWidth.toLong() * bounds.outHeight
    if (type in WEB_IMAGE_TYPES && file.length() in 1..MAX_IMAGE_BYTES.toLong() && pixels <= MAX_COMIC_PIXELS) {
        val bytes = file.inputStream().use { input ->
            ByteArrayOutputStream().use { output ->
                val buffer = ByteArray(COPY_BUFFER)
                var size = input.read(buffer)
                while (size > 0) {
                    require(output.size() <= MAX_IMAGE_BYTES - size) { "漫画图片过大" }
                    output.write(buffer, 0, size)
                    size = input.read(buffer)
                }
                output.toByteArray()
            }
        }
        return WebPageImage(bytes, type)
    }
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (pixels / inSampleSize / inSampleSize > MAX_COMIC_PIXELS ||
            maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > MAX_DECODE_EDGE
        ) {
            inSampleSize *= 2
        }
    }
    val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path, options)) { "漫画图片无法解码" }
    return bitmap.encodeWebPage()
}

private fun Bitmap.encodeWebPage(): WebPageImage = try {
    val output = ByteArrayOutputStream()

    @Suppress("DEPRECATION")
    val format = if (hasAlpha()) Bitmap.CompressFormat.WEBP else Bitmap.CompressFormat.JPEG
    check(compress(format, WEB_IMAGE_QUALITY, output) && output.size() <= MAX_IMAGE_BYTES) { "页面图片过大或编码失败" }
    WebPageImage(output.toByteArray(), if (hasAlpha()) "image/webp" else "image/jpeg")
} finally {
    recycle()
}

private val WEB_IMAGE_TYPES = setOf("image/jpeg", "image/png", "image/webp", "image/gif")
private val WEB_TEXT_ORIGINS = setOf("loc_book", "loc_book:txt", "loc_book:epub")
private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
private const val MAX_COMIC_PIXELS = 4_000_000L
private const val MAX_DECODE_EDGE = 8192
private const val WEB_PDF_EDGE = 2048
private const val WEB_IMAGE_QUALITY = 90
private const val COPY_BUFFER = 8192
