package io.shenread.core.data.download

import io.shenread.core.contracts.source.TransientNetworkException
import io.shenread.core.data.source.checkDownloadResponse
import io.shenread.core.database.entity.DownloadTaskEntity
import io.shenread.core.datastore.DownloadSettingsStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

internal class DownloadHttpException(val status: Int) : IOException("HTTP $status")
internal class AdaptiveManifest(val mime: String) : IOException()

data class FileCheckpoint(
    val bytes: Long,
    val total: Long,
    val etag: String?,
    val modified: String?,
    val notice: String? = null,
)

/** Protocol adapters supply credentials/response inspection; byte transfer and checkpoint rules stay here. */
internal data class FileTransferOptions(
    val execute: (suspend (Request) -> Response)? = null,
    val inspect: suspend (Response) -> Unit = {},
    val maxBytes: Long = Long.MAX_VALUE,
    val expectedSize: Long = -1,
    val minimumFreeBytes: Long = 0,
    val detectMedia: Boolean = true,
)

/** One HTTP attempt. Retry budgets belong to the durable task runner, never this transport. */
@Singleton
class DirectFileDownloader @Inject constructor(private val settings: DownloadSettingsStore?) {
    /** JVM tests can use the transport without Android DataStore-backed settings. */
    constructor() : this(null)

    private val client = OkHttpClient.Builder().retryOnConnectionFailure(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .apply { io.shenread.core.data.source.SourceTls.configure(this) }.build()

    suspend fun download(
        task: DownloadTaskEntity,
        headers: Map<String, String>,
        partial: File,
        onProgress: suspend (FileCheckpoint) -> Unit,
    ) = download(task, headers, partial, FileTransferOptions(), onProgress)

    internal suspend fun download(
        task: DownloadTaskEntity,
        headers: Map<String, String>,
        partial: File,
        options: FileTransferOptions,
        onProgress: suspend (FileCheckpoint) -> Unit,
    ) = coroutineScope {
        check(partial.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "无法创建下载目录" }
        val validator = task.etag?.takeUnless { it.startsWith("W/") } ?: task.lastModified
        val offset = if (validator != null && partial.exists()) partial.length() else 0L
        val request = Request.Builder().url(task.url).apply {
            headers.forEach { (name, value) -> header(name, value) }
            header("Accept-Encoding", "identity")
            removeHeader("Range")
            removeHeader("If-Range")
            if (offset > 0) {
                header("Range", "bytes=$offset-")
                header("If-Range", checkNotNull(validator))
            }
        }.build()
        val call = if (options.execute == null) client.newCall(request) else null
        val cancellation = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call?.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) {
                val response = try {
                    options.execute?.invoke(request) ?: checkNotNull(call).execute()
                } catch (error: IOException) {
                    currentCoroutineContext().ensureActive()
                    throw networkFailure(error)
                }
                response.use { copy(task, it, partial, offset, options, onProgress) }
            }
        } finally {
            cancellation.cancel()
        }
    }

    private suspend fun copy(
        task: DownloadTaskEntity,
        response: Response,
        partial: File,
        requestedOffset: Long,
        options: FileTransferOptions,
        progress: suspend (FileCheckpoint) -> Unit,
    ) {
        if (response.code in EXPIRED_HTTP_CODES) {
            throw DownloadHttpException(response.code)
        }
        val etag = response.header("ETag")
        val modified = response.header("Last-Modified")?.takeIf { strongLastModified(it, response.header("Date")) }
        val range = response.header("Content-Range")
        if (response.code == HTTP_RANGE_NOT_SATISFIABLE) {
            val size = range?.substringAfter("bytes */", "")?.toLongOrNull()
            check(size != null && requestedOffset == size && sameValidator(task, etag, modified)) {
                "远端文件范围已变化，请重新下载"
            }
            require(size <= options.maxBytes) { "文件超过导入大小上限" }
            require(options.expectedSize < 0 || size == options.expectedSize) { "远端文件大小已变化，请刷新后重试" }
            progress(FileCheckpoint(size, size, etag, modified))
            return
        }
        checkDownloadResponse(response.code, response.headers.toMultimap())
        val mime = response.body.contentType()?.toString()?.substringBefore(';').orEmpty()
        val mediaMime = adaptiveMime(task.url, mime)
        if (options.detectMedia && mediaMime != null) throw AdaptiveManifest(mediaMime)
        inspectResponse(response, options)
        val bodyLength = response.body.contentLength()
        val start: Long
        val total: Long
        if (response.code == java.net.HttpURLConnection.HTTP_PARTIAL) {
            val parsed = parseContentRange(range)
            check(parsed != null && parsed.first == requestedOffset) { "服务器返回了错误的续传区间" }
            check(requestedOffset == 0L || sameValidator(task, etag, modified)) { "远端文件已变化，请重新下载" }
            start = requestedOffset
            total = parsed.second
        } else {
            start = 0
            total = bodyLength
        }
        val notice = if (partial.length() > 0 && start == 0L) "服务器未续传或文件已变化，已从头下载" else null
        require(total <= options.maxBytes) { "文件超过导入大小上限" }
        if (total > 0) {
            require(partial.parentFile!!.usableSpace > total - start + options.minimumFreeBytes) {
                "存储空间不足"
            }
        }
        writeBody(response, partial, FileCheckpoint(start, total, etag, modified, notice), options, progress)
    }

    private suspend fun inspectResponse(response: Response, options: FileTransferOptions) {
        try {
            options.inspect(response)
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            throw networkFailure(error)
        }
    }

    @Suppress("CognitiveComplexMethod")
    private suspend fun writeBody(
        response: Response,
        partial: File,
        initial: FileCheckpoint,
        options: FileTransferOptions,
        progress: suspend (FileCheckpoint) -> Unit,
    ) {
        val start = initial.bytes
        val total = initial.total
        val etag = initial.etag
        val modified = initial.modified
        val speedLimit = settings?.speedLimitBytesPerSecond?.first()?.toLong() ?: 0L
        val startedAt = System.nanoTime()
        RandomAccessFile(partial, "rw").use { file ->
            file.setLength(start)
            file.seek(start)
            var bytes = start
            var checkpoint = System.nanoTime()
            progress(initial)
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            response.body.byteStream().use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = try {
                        input.read(buffer)
                    } catch (error: IOException) {
                        currentCoroutineContext().ensureActive()
                        throw networkFailure(error)
                    }
                    if (count < 0) break
                    require(bytes + count <= options.maxBytes) { "文件超过导入大小上限" }
                    file.write(buffer, 0, count)
                    bytes += count
                    if (speedLimit > 0) {
                        val expectedNanos = (bytes - start) * NANOS_PER_SECOND / speedLimit
                        val waitNanos = expectedNanos - (System.nanoTime() - startedAt)
                        if (waitNanos > 0) delay((waitNanos / NANOS_PER_MILLISECOND).coerceAtLeast(1L))
                    }
                    if (System.nanoTime() - checkpoint >= CHECKPOINT_NANOS) {
                        file.fd.sync()
                        progress(FileCheckpoint(bytes, total, etag, modified))
                        checkpoint = System.nanoTime()
                    }
                }
            }
            if (total >= 0 && bytes != total) throw TransientNetworkException("连接提前结束，文件尚未下载完整")
            if (options.expectedSize >= 0) require(bytes == options.expectedSize) { "远端文件大小已变化，请刷新后重试" }
            file.fd.sync()
            progress(FileCheckpoint(bytes, total.takeIf { it >= 0 } ?: bytes, etag, modified))
        }
    }

    private fun sameValidator(task: DownloadTaskEntity, etag: String?, modified: String?): Boolean =
        task.etag?.takeUnless { it.startsWith("W/") }?.let { it == etag }
            ?: (task.lastModified != null && task.lastModified == modified)

    private fun networkFailure(error: IOException): IOException =
        if (error is javax.net.ssl.SSLException) error else TransientNetworkException("网络连接中断", cause = error)

    private companion object {
        const val CHECKPOINT_NANOS = 500_000_000L
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val NANOS_PER_MILLISECOND = 1_000_000L
    }
}

internal fun adaptiveMime(url: String, mime: String = ""): String? = when {
    mime.contains("mpegurl", true) || url.substringBefore('?').endsWith(".m3u8", true) -> "application/x-mpegURL"
    mime.contains("dash+xml", true) || url.substringBefore('?').endsWith(".mpd", true) -> "application/dash+xml"
    else -> null
}

internal fun parseContentRange(value: String?): Pair<Long, Long>? {
    if (value == null || !value.startsWith("bytes ")) return null
    val parts = value.removePrefix("bytes ").split('-', '/')
    if (parts.size != 3) return null
    val start = parts[0].toLongOrNull() ?: return null
    val end = parts[1].toLongOrNull() ?: return null
    val total = parts[2].toLongOrNull() ?: return null
    return if (start >= 0 && end >= start && total > end) start to total else null
}

private fun strongLastModified(modified: String, date: String?): Boolean = runCatching {
    val format = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
    val modifiedAt = java.time.ZonedDateTime.parse(modified, format).toInstant()
    val servedAt = java.time.ZonedDateTime.parse(date ?: return false, format).toInstant()
    java.time.Duration.between(modifiedAt, servedAt).seconds >= LAST_MODIFIED_SAFETY_SECONDS
}.getOrDefault(false)
