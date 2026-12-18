// HTTP/WebDAV status codes and fixed transport wire limits.
@file:Suppress("MagicNumber")

package io.shenread.core.data.sync

import android.util.Xml
import io.shenread.core.model.book.ProgressClocks
import io.shenread.core.model.book.ProgressEvent
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class RemoteProgressHead(val event: ProgressEvent, val etag: String?)

/** Own authenticated client: no source cookies, logging interceptors, redirects or shared credentials. */
@Singleton
class WebDavProgressTransport @Inject constructor() {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(
            15,
            TimeUnit.SECONDS,
        ).readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()

    internal suspend fun read(account: WebDavAccount, bookKey: String): List<RemoteProgressHead> {
        val collection = collection(account, bookKey)
        val request = request(account, collection).header("Depth", "1").method(
            "PROPFIND",
            "<?xml version='1.0'?><d:propfind xmlns:d='DAV:'><d:prop><d:getetag/></d:prop></d:propfind>"
                .toRequestBody("application/xml; charset=utf-8".toMediaType()),
        ).build()
        val xml = exchange(request) { response ->
            if (response.code == 404) return@exchange null
            checkStatus(response, setOf(207))
            limited(response, LIST_LIMIT)
        } ?: return emptyList()
        val files = parseFiles(xml, collection)
        return files.map { name ->
            exchange(request(account, requireNotNull(collection.resolve(name))).get().build()) { response ->
                checkStatus(response, setOf(200))
                val event = ProgressWire.decode(limited(response, ProgressWire.MAX_BYTES))
                require(event.bookKey == bookKey && event.deviceId + ".json" == name) { "WebDAV 进度文件与书籍或设备不匹配" }
                RemoteProgressHead(event, response.header("ETag"))
            }
        }.also { heads ->
            require(heads.map { it.event.id }.distinct().size == heads.size) { "WebDAV 进度标识重复" }
        }
    }

    internal suspend fun write(account: WebDavAccount, event: ProgressEvent, previous: RemoteProgressHead?) {
        if (previous != null) {
            if (previous.event == event) return
            require(ProgressClocks.dominates(event.clock, previous.event.clock)) {
                "远端设备版本与本机不一致，请重新获取进度后处理冲突"
            }
            require(previous.etag != null && !previous.etag.startsWith("W/")) { "WebDAV 未提供强 ETag，无法安全更新进度" }
        }
        val app = requireNotNull(account.settings.endpoint.toHttpUrl().resolve("shenread-progress-v1/"))
        mkdir(account, app)
        val folder = collection(account, event.bookKey)
        mkdir(account, folder)
        val request = request(account, requireNotNull(folder.resolve(event.deviceId + ".json")))
            .header(if (previous == null) "If-None-Match" else "If-Match", previous?.etag ?: "*")
            .put(ProgressWire.encode(event).toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        exchange(request) { checkStatus(it, setOf(200, 201, 204)) }
    }

    private suspend fun mkdir(account: WebDavAccount, url: HttpUrl) {
        exchange(request(account, url).method("MKCOL", null).build()) {
            checkStatus(it, setOf(201, 405))
        }
    }

    private suspend fun <T> exchange(request: Request, consume: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) {
                    continuation.resumeWithException(error)
                }

                // Resume the waiting coroutine on parser and validation failures too.
                @Suppress("TooGenericExceptionCaught")
                override fun onResponse(call: Call, response: Response) {
                    try {
                        continuation.resume(response.use(consume))
                    } catch (
                        error: Exception,
                    ) {
                        continuation.resumeWithException(error)
                    }
                }
            })
        }

    private fun collection(account: WebDavAccount, key: String): HttpUrl =
        requireNotNull(account.settings.endpoint.toHttpUrl().resolve("shenread-progress-v1/$key/"))

    private fun request(account: WebDavAccount, url: HttpUrl): Request.Builder = Request.Builder().url(url)
        .header("Authorization", Credentials.basic(account.settings.username, account.password, Charsets.UTF_8))
        .header("Cache-Control", "no-cache")

    private fun checkStatus(response: Response, accepted: Set<Int>) {
        if (response.code in accepted) return
        val reason = when (response.code) {
            401, 403 -> "WebDAV 账号无权限，请检查账户和目录权限"
            412 -> "WebDAV 进度在提交期间变化，稍后将重新同步"
            301, 302, 307, 308 -> "WebDAV 地址发生重定向，请填写最终目录地址"
            else -> "WebDAV 请求失败，HTTP " + response.code
        }
        throw IOException(reason)
    }

    private fun limited(response: Response, limit: Int): String {
        val body = response.body
        require(body.contentLength() <= limit) { "WebDAV 响应过大" }
        return body.byteStream().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (output.size() <= limit) {
                val count = input.read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            require(output.size() <= limit) { "WebDAV 响应过大" }
            output.toString(Charsets.UTF_8.name())
        }
    }

    private fun parseFiles(xml: String, collection: HttpUrl): List<String> {
        require(!xml.contains(Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE))) { "WebDAV 返回了不安全的 XML" }
        val parser = Xml.newPullParser().apply { setInput(xml.reader()) }
        val names = mutableSetOf<String>()
        var responseDepth = -1
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name.substringAfter(':') == "response") {
                responseDepth = parser.depth
            } else if (parser.eventType == XmlPullParser.START_TAG && parser.depth == responseDepth + 1 &&
                parser.name.substringAfter(':') == "href"
            ) {
                val url = collection.resolve(parser.nextText())
                val name = url?.pathSegments?.lastOrNull().orEmpty()
                if (name.matches(Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}[.]json")) &&
                    url == collection.resolve(name)
                ) {
                    names += name
                }
                require(names.size <= 64) { "WebDAV 同步设备数量超过 64 台" }
            }
            parser.next()
        }
        return names.sorted()
    }

    private companion object {
        const val LIST_LIMIT = 1024 * 1024
    }
}
