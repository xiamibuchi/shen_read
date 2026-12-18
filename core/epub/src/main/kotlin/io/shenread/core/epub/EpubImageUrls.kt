@file:Suppress("MagicNumber")

package io.shenread.core.epub

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import io.shenread.core.model.book.ReaderImageInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.getOrElse
import java.io.File
import java.net.URI
import org.readium.r2.shared.util.use as useReadium

/** Resolve native WebView image hits back to an original publication resource. */
internal object EpubImageUrls {
    fun resolve(base: String, source: String): String? = runCatching {
        val origin = URI("https://readium_package/")
        val document = URI(base).let { if (it.isAbsolute) it else origin.resolve(it) }
        val target = document.resolve(source).normalize()
        if (target.scheme != "https" || target.rawAuthority !in setOf("readium_package", "shenread-note.invalid") ||
            target.userInfo != null || target.port != -1 || target.rawQuery != null
        ) {
            return null
        }
        target.rawPath.removePrefix("/").takeIf { it.isNotEmpty() && !it.startsWith("../") }
    }.getOrNull()
}

/** Native long-press remains available for images embedded in note WebViews. */
internal fun installEpubImageActions(root: View?, session: ReadiumSession) {
    if (root is WebView) {
        root.setOnLongClickListener {
            val hit = root.hitTestResult
            if (hit.type == WebView.HitTestResult.IMAGE_TYPE ||
                hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
            ) {
                hit.extra?.let { session.activateImage(root.url.orEmpty(), it) } == true
            } else {
                false
            }
        }
    }
    if (root is ViewGroup) {
        for (index in 0 until root.childCount) {
            installEpubImageActions(
                root.getChildAt(index),
                session,
            )
        }
    }
}

internal suspend fun copyEpubImage(publication: Publication, href: String, target: File): ReaderImageInfo =
    withContext(Dispatchers.IO) {
        val link = requireNotNull(Url(href)?.let(publication::linkWithHref)) { "书内图片已不可用，请重新打开图片" }
        val mime = link.mediaType?.toString().orEmpty()
        require(mime.startsWith("image/")) { "此资源不是图片" }
        val resource = requireNotNull(publication.get(link)) { "图片资源读取失败，请重试" }
        resource.useReadium {
            val length = it.length().getOrElse { error("无法读取图片大小，请重试") }
            require(length in 1..MAX_IMAGE_BYTES) { "图片超过 128 MiB，暂不支持单独打开" }
            target.outputStream().use { output ->
                var offset = 0L
                while (offset < length) {
                    currentCoroutineContext().ensureActive()
                    val end = minOf(length - 1, offset + COPY_BYTES - 1)
                    val bytes = it.read(offset..end).getOrElse { error("图片读取中断，请重试") }
                    check(bytes.isNotEmpty() && bytes.size <= end - offset + 1) { "图片资源不完整，请重试" }
                    output.write(bytes)
                    offset += bytes.size
                }
            }
        }
        ReaderImageInfo(URI(href).path.substringAfterLast('/'), mime)
    }

private const val MAX_IMAGE_BYTES = 128L * 1024 * 1024
private const val COPY_BYTES = 64L * 1024
