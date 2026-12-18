package io.shenread.core.data.source

import android.content.Context
import android.webkit.WebResourceResponse
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.contracts.repository.BookImageRepository
import io.shenread.core.data.download.DirectFileDownloader
import io.shenread.core.data.download.FileTransferOptions
import io.shenread.core.database.entity.DownloadTaskEntity
import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.model.source.SubscriptionArticle
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class ContentResourceProgress(val completed: Int, val total: Int, val bytes: Long, val message: String? = null)

/** A resumable static resource graph. Uncaptured dynamic requests are explicitly marked partial. */
@Singleton
class ContentOfflineAssets @Inject constructor(
    @ApplicationContext context: Context,
    private val images: BookImageRepository,
    private val transfer: DirectFileDownloader = DirectFileDownloader(),
    private val host: OkHttpHostServices = OkHttpHostServices(DEFAULT_TIMEOUT_SECONDS),
    private val media: ContentOfflineMediaStore? = null,
) {
    val root = File(context.filesDir, "subscription-offline")

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun ensureArchiveReady() {
        val active = root.walkTopDown().filter { it.isDirectory && it.name == "cache" }.any {
            androidx.media3.datasource.cache.SimpleCache.isCacheFolderLocked(it)
        }
        check(!active) { "请先停止订阅媒体播放或暂停离线任务，再备份或恢复" }
    }
    private val gson = Gson()
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private fun directory(id: String): File {
        require(id.matches(Regex("[a-f0-9]{64}"))) { "无效文章标识" }
        return File(root, id)
    }
    private fun resource(id: String, url: String) = File(directory(id), ContentSourceParser.key(id, url))

    suspend fun save(article: SubscriptionArticle, headers: Map<String, String>): Pair<String, Long> = try {
        saveBundle(article, headers, "IMAGES")
    } catch (failure: java.io.IOException) {
        android.util.Log.w("ContentOffline", "文章部分资源未保存", failure)
        "PARTIAL" to (
            directory(article.id).listFiles().orEmpty().filter { it.name.matches(Regex("[a-f0-9]{64}")) }
                .sumOf { it.length() } + article.content.orEmpty().toByteArray().size
            )
    }

    @Suppress("TooGenericExceptionCaught") // Each resource fails independently; cancellation always propagates.
    suspend fun saveBundle(
        article: SubscriptionArticle,
        headers: Map<String, String>,
        mode: String,
        extraCss: String = "",
        onProgress: suspend (ContentResourceProgress) -> Unit = {},
    ): Pair<String, Long> = locks.getOrPut(article.id) { Mutex() }.withLock {
        withContext(Dispatchers.IO) {
            directory(article.id).mkdirs()
            val graph = ContentResourceGraph(mode == "FULL")
            graph.html(ContentArticleHtml.body(article), article.url)
            if (mode == "FULL") graph.css(extraCss, article.url)
            var bytes = article.content.orEmpty().toByteArray().size.toLong()
            var completed = 0
            val errors = mutableListOf<String>()
            while (true) {
                currentCoroutineContext().ensureActive()
                val (url, kind) = graph.next() ?: break
                try {
                    check(bytes < MAX_ARTICLE_BYTES) { "文章资源超过 512 MiB" }
                    val saved = fetchResource(article, url, kind, headers, MAX_ARTICLE_BYTES - bytes) { count ->
                        onProgress(ContentResourceProgress(completed, graph.resources.size, bytes + count, url))
                    }
                    bytes += saved.bytes
                    discover(graph, saved, url)
                    completed++
                } catch (
                    cancel: CancellationException,
                ) {
                    throw cancel
                } catch (failure: Exception) {
                    errors += "$url：${failure.message}"
                }
                onProgress(ContentResourceProgress(completed, graph.resources.size, bytes, errors.lastOrNull()))
            }
            File(directory(article.id), "resources.json").writeText(gson.toJson(graph.resources))
            File(directory(article.id), "errors.json").writeText(gson.toJson(errors))
            if (errors.isNotEmpty()) throw java.io.IOException("${errors.size} 项资源失败，可重试；${errors.first()}")
            val state = when {
                graph.partial -> "PARTIAL"
                mode == "FULL" -> "FULL"
                else -> "IMAGES"
            }
            state to bytes
        }
    }

    private data class StoredResource(val bytes: Long, val mime: String? = null, val file: File? = null)

    private fun discover(graph: ContentResourceGraph, saved: StoredResource, url: String) {
        when (saved.mime) {
            "text/css" -> graph.css(requireNotNull(saved.file).readText(), url)
            "text/html" -> graph.html(requireNotNull(saved.file).readText(), url)
        }
    }

    private suspend fun fetchResource(
        article: SubscriptionArticle,
        url: String,
        kind: String,
        headers: Map<String, String>,
        limit: Long,
        progress: suspend (Long) -> Unit,
    ): StoredResource {
        val adaptive = media?.saved(article.id, url)
        if (adaptive?.complete == true) return StoredResource(adaptive.bytes)
        val target = resource(article.id, url)
        if (!target.isFile) {
            if (kind == "IMAGE") {
                val prepared = images.prepare(BookImageRequest(url, article.sourceUrl))
                val data = images.load(
                    prepared.copy(headers = headers + prepared.headers),
                    minOf(MAX_IMAGE_BYTES, limit.toInt()),
                )
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                check(
                    bounds.outWidth > 0 || data.decodeToString(0, minOf(data.size, IMAGE_PROBE_BYTES)).contains("<svg"),
                ) {
                    "图片响应无法识别"
                }
                File(target.path + ".part").writeBytes(data)
            } else {
                val checkpoint = File(target.path + ".checkpoint")
                val previous = checkpoint.takeIf(File::isFile)?.readText()?.let {
                    gson.fromJson(it, io.shenread.core.data.download.FileCheckpoint::class.java)
                }
                val task = DownloadTaskEntity(
                    identity = article.id + url,
                    bookId = "",
                    chapterIndex = null,
                    title = article.title,
                    url = url,
                    fileName = target.name,
                    etag = previous?.etag,
                    lastModified = previous?.modified,
                )
                val cookie = host.getCookie(article.sourceUrl, url)
                val requestHeaders = headers + mapOf("Referer" to article.url) +
                    (if (cookie.isBlank()) emptyMap() else mapOf("Cookie" to cookie))
                try {
                    transfer.download(
                        task,
                        requestHeaders,
                        File(target.path + ".part"),
                        FileTransferOptions(maxBytes = minOf(MAX_FILE_BYTES, limit)),
                    ) { update ->
                        checkpoint.writeText(gson.toJson(update))
                        progress(update.bytes)
                    }
                } catch (adaptive: io.shenread.core.data.download.AdaptiveManifest) {
                    val size = requireNotNull(media) {
                        "媒体离线组件不可用"
                    }.download(article, url, requestHeaders, adaptive.mime) { count ->
                        check(count <= limit) { "文章资源超过 512 MiB" }
                        progress(count)
                    }
                    return StoredResource(size)
                }
            }
            check(File(target.path + ".part").renameTo(target)) { "无法保存文章资源" }
        }
        val mime = mime(target, url, kind)
        File(target.path + ".mime").writeText(mime)
        return StoredResource(target.length(), mime, target)
    }

    fun intercept(id: String, url: String): WebResourceResponse? {
        val file = resource(id, url.substringBefore('#'))
        if (!file.isFile) return null
        val mime = File(file.path + ".mime").takeIf(File::isFile)?.readText() ?: mime(file, url, "IMAGE")
        return WebResourceResponse(
            mime,
            if (mime.startsWith("text/") || "javascript" in mime) "utf-8" else null,
            file.inputStream(),
        )
    }
    fun file(id: String, url: String): File? = resource(id, url.substringBefore('#')).takeIf(File::isFile)
    suspend fun clear(id: String) = locks.getOrPut(id) { Mutex() }.withLock {
        withContext(Dispatchers.IO) {
            media?.release(id)
            directory(id).takeIf(File::exists)?.deleteRecursively()
            Unit
        }
    }
    private fun mime(file: File, url: String, kind: String): String = when (kind) {
        "HTML" -> "text/html"

        "CSS" -> "text/css"

        "SCRIPT" -> "application/javascript"

        else -> file.inputStream().buffered().use { java.net.URLConnection.guessContentTypeFromStream(it) }
            ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                url.substringBefore('?').substringAfterLast('.'),
            )
            ?: "application/octet-stream"
    }
    private companion object {
        const val DEFAULT_TIMEOUT_SECONDS = 30L
        const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
        const val IMAGE_PROBE_BYTES = 1024
        const val MAX_FILE_BYTES = 256L * 1024 * 1024
        const val MAX_ARTICLE_BYTES = 512L * 1024 * 1024
    }
}
