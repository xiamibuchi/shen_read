package io.shenread.core.data.source

import android.content.Context
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.data.download.AdaptiveMediaDownloader
import io.shenread.core.database.entity.DownloadTaskEntity
import io.shenread.core.model.source.SubscriptionArticle
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class ContentOfflineMedia(
    val taskId: Long,
    val url: String,
    val mime: String,
    val tracks: String? = null,
    val bytes: Long = 0,
    val complete: Boolean = false,
)

/** Uses the existing Media3 HLS/DASH downloader, with an archive-portable article-owned cache. */
@Singleton
class ContentOfflineMediaStore @Inject constructor(
    @ApplicationContext context: Context,
    private val downloader: AdaptiveMediaDownloader,
) {
    private val root = File(context.filesDir, "subscription-offline")
    private val gson = Gson()
    private fun folder(id: String, url: String): File {
        require(id.matches(Regex("[a-f0-9]{64}")))
        return File(root, "$id/${ContentSourceParser.key(id, url)}-media")
    }
    private fun record(id: String, url: String) = File(folder(id, url), "info.json")
    fun saved(id: String, url: String): ContentOfflineMedia? = record(id, url).takeIf(File::isFile)?.let {
        gson.fromJson(it.readText(), ContentOfflineMedia::class.java)
    }?.takeIf { it.url == url && it.taskId == taskId(id, url) }
    fun directory(id: String, url: String) = File(folder(id, url), "cache")
    private fun taskId(id: String, url: String): Long = -1L -
        (
            ContentSourceParser.key(
                id,
                url,
            ).take(HASH_HEX_DIGITS).toULong(HEX_RADIX) and Long.MAX_VALUE.toULong()
            ).toLong()

    suspend fun download(
        article: SubscriptionArticle,
        url: String,
        headers: Map<String, String>,
        mime: String,
        progress: suspend (Long) -> Unit,
    ): Long {
        folder(article.id, url).mkdirs()
        var state = saved(article.id, url) ?: ContentOfflineMedia(taskId(article.id, url), url, mime)
        if (state.complete) return state.bytes
        fun save() {
            val target = record(article.id, url)
            val part = File(target.path + ".part")
            part.writeText(gson.toJson(state))
            check(part.renameTo(target)) { "无法保存媒体续传记录" }
        }
        save()
        val task =
            DownloadTaskEntity(
                id = state.taskId, identity = "article:${article.id}:$url", bookId = "", chapterIndex = null,
                title = article.title, url = url, fileName = "media", mimeType = mime, streamKeys = state.tracks,
            )
        try {
            downloader.download(
                task,
                headers,
                saveTracks = {
                    state = state.copy(tracks = it)
                    save()
                },
                directory = directory(article.id, url),
            ) { update ->
                check(update.bytes <= MAX_MEDIA_BYTES) { "单个媒体超过 256 MiB" }
                state = state.copy(bytes = update.bytes)
                save()
                progress(update.bytes)
            }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                downloader.releaseDirectory(directory(article.id, url))
            }
        }
        state = state.copy(complete = true)
        save()
        return state.bytes
    }
    suspend fun release(id: String) {
        val article = File(root, id)
        article.listFiles().orEmpty().filter { it.isDirectory && it.name.endsWith("-media") }.forEach {
            downloader.releaseDirectory(File(it, "cache"))
        }
    }
    private companion object {
        const val HASH_HEX_DIGITS = 16
        const val HEX_RADIX = 16
        const val MAX_MEDIA_BYTES = 256L * 1024 * 1024
    }
}
