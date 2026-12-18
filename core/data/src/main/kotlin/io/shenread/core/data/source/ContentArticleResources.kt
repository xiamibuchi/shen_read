package io.shenread.core.data.source

import android.webkit.MimeTypeMap
import io.shenread.core.contracts.repository.BookImageRepository
import io.shenread.core.model.book.ReaderImageInfo
import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.model.source.SubscriptionArticle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.io.File
import javax.inject.Inject

data class ContentMediaLink(val url: String, val video: Boolean)

class ContentArticleResources @Inject constructor(
    private val images: BookImageRepository,
    private val offline: ContentOfflineAssets,
) {
    fun images(article: SubscriptionArticle): List<String> = Jsoup.parse(ContentArticleHtml.body(article), article.url)
        .select("img[src]").map { it.absUrl("src") }.filter(String::isNotBlank).distinct()
    fun media(article: SubscriptionArticle): List<ContentMediaLink> =
        Jsoup.parse(ContentArticleHtml.body(article), article.url)
            .select("video[src],audio[src],video source[src],audio source[src]").map {
                ContentMediaLink(it.absUrl("src"), it.tagName() == "video" || it.parent()?.tagName() == "video")
            }.filter { it.url.startsWith("https://") || it.url.startsWith("http://") }.distinct()
    fun text(article: SubscriptionArticle): String = Jsoup.parse(ContentArticleHtml.body(article)).apply {
        select("script,style,iframe,video,audio").remove()
        select("p,br,div,h1,h2,h3,li").append("\\n")
    }.text().replace("\\n", "\n")

    suspend fun copyImage(article: SubscriptionArticle, url: String, target: File): ReaderImageInfo =
        withContext(Dispatchers.IO) {
            val saved = offline.file(article.id, url)
            if (saved != null) {
                saved.copyTo(target, overwrite = true)
            } else {
                val prepared = images.prepare(BookImageRequest(url, article.sourceUrl))
                target.writeBytes(images.load(prepared, MAX_VIEWER_IMAGE_BYTES))
            }
            val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(target.path, options)
            val guessed = target.inputStream().buffered().use { java.net.URLConnection.guessContentTypeFromStream(it) }
            val mime = options.outMimeType ?: guessed
                ?: "image/svg+xml"
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "png"
            ReaderImageInfo("article-image.$extension", mime)
        }
    private companion object {
        const val MAX_VIEWER_IMAGE_BYTES = 32 * 1024 * 1024
    }
}
