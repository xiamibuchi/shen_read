@file:Suppress("MagicNumber") // WebDAV status codes, binary signatures and bounded transport/crypto sizes.

package io.shenread.core.data.remotelibrary

import io.shenread.core.archive.ArchiveFormat
import io.shenread.core.contracts.source.TransientNetworkException
import io.shenread.core.data.download.DirectFileDownloader
import io.shenread.core.data.download.DownloadFiles
import io.shenread.core.data.download.FileCheckpoint
import io.shenread.core.data.download.FileTransferOptions
import io.shenread.core.database.entity.DownloadTaskEntity
import io.shenread.core.model.book.LibraryEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resumeWithException

/** Separate clients have no source cookies or shared credentials. Browsing never creates directories. */
internal class LibraryHttp(private val connection: LibraryConnection? = null) {
    private val root = connection?.root?.toHttpUrl()
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).apply {
            connection?.let {
                authenticator(DavDigest(it.username, it.password))
                if (it.server.allowInvalidCertificate) {
                    val trust = object : X509TrustManager {
                        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                    }
                    val ssl = SSLContext.getInstance("TLS").apply {
                        init(null, arrayOf<TrustManager>(trust), SecureRandom())
                    }
                    sslSocketFactory(ssl.socketFactory, trust)
                    hostnameVerifier { _, _ -> true }
                }
            }
        }.build()

    private fun request(url: HttpUrl): Request.Builder = Request.Builder().url(url).apply {
        connection?.let {
            if (it.username.isNotEmpty() || it.password.isNotEmpty()) {
                header("Authorization", Credentials.basic(it.username, it.password))
            }
        }
    }

    suspend fun list(path: String): List<LibraryEntry> {
        val base = requireNotNull(root)
        val url = DavListing.resolve(base, path)
        return propfind(url, "1").use { response ->
            DavListing.parse(base, url, bounded(response, 16 * 1024 * 1024))
        }
    }

    suspend fun stat(path: String): LibraryEntry? {
        val base = requireNotNull(root)
        return try {
            propfind(DavListing.resolve(base, path), "0").use {
                DavListing.parse(base, base, bounded(it, 1024 * 1024)).firstOrNull { entry -> entry.path == path }
            }
        } catch (error: LibraryHttpException) {
            if (error.code == 404) null else throw error
        }
    }

    private suspend fun propfind(url: HttpUrl, depth: String): Response {
        val xml = "<?xml version='1.0'?><d:propfind xmlns:d='DAV:'><d:prop>" +
            "<d:displayname/><d:resourcetype/><d:getcontentlength/><d:getlastmodified/><d:getetag/>" +
            "</d:prop></d:propfind>"
        return execute(
            request(url).header("Depth", depth).method(
                "PROPFIND",
                xml.toRequestBody("application/xml; charset=utf-8".toMediaType()),
            ).build(),
        ).also { checkStatus(it) }
    }

    fun fileUrl(input: String): String {
        val url = root?.let { DavListing.resolve(it, input) } ?: input.toHttpUrl()
        require(url.username.isEmpty() && url.password.isEmpty()) { "请在书库设置中填写账号密码" }
        return url.toString()
    }

    /** Protocol metadata is adapted here; all range validation, throttling and byte writes use the shared downloader. */
    suspend fun download(
        input: String,
        directory: File,
        expected: LibraryEntry? = null,
        forceFile: Boolean = false,
        progress: suspend (Long, Long) -> Unit = { _, _ -> },
        downloader: DirectFileDownloader = DirectFileDownloader(),
        checkpoint: DownloadTaskEntity? = null,
        saveCheckpoint: suspend (FileCheckpoint) -> Unit = {},
        saveName: suspend (String, String?) -> Unit = { _, _ -> },
    ): File? {
        val url = fileUrl(input)
        val task = checkpoint?.copy(url = url) ?: DownloadTaskEntity(
            identity = "library-protocol",
            bookId = "",
            chapterIndex = null,
            title = "",
            url = url,
            fileName = expected?.name ?: "download.bin",
            etag = expected?.etag,
        )
        var filename = task.fileName
        val options = FileTransferOptions(
            execute = { request ->
                val authenticated = request.newBuilder().apply {
                    connection?.let {
                        if (it.username.isNotEmpty() || it.password.isNotEmpty()) {
                            header("Authorization", Credentials.basic(it.username, it.password))
                        }
                    }
                }.build()
                execute(authenticated)
            },
            inspect = { response ->
                filename = responseName(response, expected, forceFile) ?: throw DetailPageResponse()
                if (response.code == 206 && task.fileName != "download.bin") filename = task.fileName
                saveName(filename, response.header("Content-Type"))
            },
            maxBytes = MAX_FILE_BYTES,
            expectedSize = expected?.size ?: -1,
            minimumFreeBytes = MIN_FREE_BYTES,
            detectMedia = false,
        )
        val partial = File(directory, "download.part")
        val headers = expected?.etag?.takeUnless { it.startsWith("W/") }?.let { mapOf("If-Match" to it) }.orEmpty()
        try {
            downloader.download(task, headers, partial, options) { update ->
                saveCheckpoint(update)
                progress(update.bytes, update.total)
            }
        } catch (_: DetailPageResponse) {
            return null
        }
        val target = File(directory, filename)
        DownloadFiles.publish(partial, target)
        return target
    }

    private fun responseName(response: Response, expected: LibraryEntry?, forceFile: Boolean): String? {
        val source = response.body.source()
        source.request(512)
        val prefix = source.peek().readByteArray(minOf(512L, source.buffer.size))
        val mime = response.body.contentType()?.toString().orEmpty().substringBefore(';').lowercase()
        val disposition = response.header("Content-Disposition").orEmpty()
        val filename = fileName(response.request.url, disposition, mime, prefix)
        val head = prefix.toString(Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n', '\t').lowercase()
        val html = mime.contains("html") || head.startsWith("<!doctype html") || head.startsWith("<html")
        if (html) {
            require(!forceFile && expected == null) { "下载地址返回网页或登录页，请检查认证和文件链接" }
            return null
        }
        val recognized = filename.substringAfterLast('.', "").lowercase() in DavListing.extensions ||
            mime.startsWith("text/plain") || disposition.contains("attachment", true) || binaryExtension(prefix) != null
        if (!recognized && !forceFile && expected == null) return null
        require(filename.substringAfterLast('.', "").lowercase() in DavListing.extensions) { "文件格式尚不支持" }
        return filename
    }

    suspend fun upload(path: String, file: File, overwriteEtag: String? = null) {
        val url = DavListing.resolve(requireNotNull(root), path)
        val builder = request(url).put(file.asRequestBody("application/octet-stream".toMediaType()))
        if (overwriteEtag == null) {
            builder.header("If-None-Match", "*")
        } else {
            require(!overwriteEtag.startsWith("W/")) { "服务器未提供强 ETag，不能安全覆盖，请另存文件" }
            builder.header("If-Match", overwriteEtag)
        }
        execute(builder.build()).use { checkStatus(it) }
    }

    private suspend fun execute(initial: Request): Response {
        var request = initial
        repeat(6) {
            val call = client.newCall(request)
            val received = call.await()
            val body = received.body
            // Keep cancellation attached while streaming the body, not only while waiting for response headers.
            val cancellation = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            val response = received.newBuilder().body(object : okhttp3.ResponseBody() {
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun source() = body.source()
                override fun close() {
                    cancellation.cancel()
                    body.close()
                }
            }).build()
            if (response.code !in listOf(301, 302, 303, 307, 308)) return response
            val location = response.header("Location")
            response.close()
            val next = location?.let { request.url.resolve(it) } ?: error("服务器重定向地址无效")
            if (root != null) {
                require(DavListing.inside(root, next)) { "书库重定向超出根目录，请填写最终书库地址" }
            } else {
                require(request.url.scheme != "https" || next.isHttps) { "下载地址重定向到不安全连接" }
            }
            request = request.newBuilder().url(next).build()
        }
        error("服务器重定向次数过多")
    }

    private fun checkStatus(response: Response) {
        if (!response.isSuccessful) {
            val code = response.code
            val headers = response.headers.toMultimap()
            response.close()
            if (code in setOf(408, 429, 500, 502, 503, 504)) {
                io.shenread.core.data.source.checkDownloadResponse(code, headers)
            }
            throw LibraryHttpException(
                code,
                when (code) {
                    401 -> "账号认证失败，请检查用户名、密码和认证方式"
                    403 -> "账号没有此目录或文件的访问权限"
                    404 -> "远端目录或文件不存在；本地书籍保留"
                    405, 501 -> "此地址未提供 WebDAV，请检查 NAS 服务和反向代理"
                    409 -> "远端目录不存在，请选择已有目录"
                    412 -> "远端文件已存在或发生变化，请刷新后重试"
                    423 -> "远端文件被锁定，请稍后重试"
                    507 -> "远端存储空间不足"
                    else -> "书库请求失败，HTTP $code"
                },
            )
        }
    }

    private suspend fun bounded(response: Response, limit: Int): ByteArray = cancellableIo {
        require(response.body.contentLength() <= limit) { "目录响应过大" }
        val bytes = response.body.byteStream().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (output.size() <= limit) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        require(bytes.size <= limit) { "目录响应过大" }
        bytes
    }

    private suspend fun <T> cancellableIo(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            throw if (error is javax.net.ssl.SSLException) {
                error
            } else {
                TransientNetworkException("网络连接中断", cause = error)
            }
        }
    }

    companion object {
        const val MAX_FILE_BYTES = 2L * 1024 * 1024 * 1024
        private const val MIN_FREE_BYTES = 32L * 1024 * 1024
        internal fun fileName(url: HttpUrl, disposition: String, mime: String, prefix: ByteArray): String {
            val encoded = Regex("""filename\*\s*=\s*UTF-8''([^;]+)""", RegexOption.IGNORE_CASE)
                .find(disposition)?.groupValues?.get(1)?.trim()?.trim('"')
            val ordinary = Regex("""filename\s*=\s*(?:"([^"]*)"|([^;]+))""", RegexOption.IGNORE_CASE).find(disposition)
            val original =
                encoded?.let { runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrNull() }
                    ?: ordinary?.let { it.groups[1]?.value ?: it.groupValues[2].trim() }
                    ?: url.pathSegments.lastOrNull().orEmpty()
            var name = original.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("""[\x00-\x1f<>:"|?*]"""), "_").trim().take(180).ifBlank { "下载图书" }
            if (name.substringAfterLast('.', "").lowercase() !in DavListing.extensions) {
                val extension = binaryExtension(prefix) ?: when (mime) {
                    "application/epub+zip" -> "epub"

                    "application/pdf" -> "pdf"

                    "text/plain" -> "txt"

                    "application/octet-stream" -> if (prefix.isNotEmpty() &&
                        prefix.none { it == 0.toByte() }
                    ) {
                        "txt"
                    } else {
                        null
                    }

                    else -> null
                }
                if (extension != null) name += ".$extension"
            }
            return name
        }

        private fun binaryExtension(prefix: ByteArray): String? {
            val head = prefix.toString(Charsets.ISO_8859_1)
            return when {
                head.startsWith("%PDF-") -> "pdf"
                head.startsWith("PK\u0003\u0004") || head.startsWith("PK\u0005\u0006") -> "zip"
                ArchiveFormat.detect(prefix) == ArchiveFormat.RAR -> "rar"
                ArchiveFormat.detect(prefix) == ArchiveFormat.SEVEN_ZIP -> "7z"
                head.length >= 68 && head.substring(60, 68) == "BOOKMOBI" -> "mobi"
                else -> null
            }
        }
    }
}

internal class LibraryHttpException(val code: Int, message: String) : IOException(message)

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) {
                continuation.resumeWithException(
                    if (e is javax.net.ssl.SSLException) e else TransientNetworkException("网络连接中断", cause = e),
                )
            }
        }
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, value, _ -> value.close() }
        }
    })
}

private class DetailPageResponse : RuntimeException()
