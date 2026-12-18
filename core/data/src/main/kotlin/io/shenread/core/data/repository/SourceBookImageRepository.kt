package io.shenread.core.data.repository

import com.google.gson.JsonParser
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookImageRepository
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.model.source.PreparedBookImage
import io.shenread.engine.SourceEngine
import io.shenread.engine.js.HostServices
import io.shenread.engine.js.JsRuntime
import io.shenread.engine.url.HttpMethod
import io.shenread.engine.url.RequestSpec
import io.shenread.engine.url.UrlResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/** Resolves current source settings before Coil's cache lookup; never decodes bitmap data on Main. */
@Singleton
class SourceBookImageRepository @Inject constructor(
    private val sources: BookSourceRepository,
    private val books: BookRepository,
    private val host: HostServices,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val offlineFiles: OfflineImageFiles? = null,
    private val sessions: SourceSessionRepository? = null,
    private val database: io.shenread.core.database.ShenReadDatabase? = null,
) : BookImageRepository {
    override suspend fun prepare(request: BookImageRequest): PreparedBookImage = withContext(ioDispatcher) {
        val book = request.bookId?.let { books.getBook(it) }
        OfflineImageFiles.portableHash(request.url)?.let { hash ->
            require(book != null && !request.isCover) { "离线漫画图片缺少书籍身份" }
            return@withContext PreparedBookImage(request, null, book, request.url, emptyMap(), book.id.value + hash)
        }
        val source = (request.sourceUrl ?: book?.origin)?.let { key ->
            sources.getSource(key) ?: database?.subscriptionDao()?.get(key, "content")?.let {
                io.shenread.core.data.source.ContentSourceCodec.bookSource(
                    io.shenread.core.data.source.ContentSourceCodec.parse(it.payload).single(),
                )
            }
        }
        val runtime = runtime(source, book, request.url)
        val spec = if (request.url.startsWith("data:", true)) {
            RequestSpec(request.url)
        } else {
            UrlResolver(SourceEngine(runtime), source?.url).resolve(request.url)
        }
        val url = spec.url
        val headers = io.shenread.core.data.source.SourceScriptSupport.headers(source?.header) {
            runtime.evalJsOrThrow(it, null)
        } + io.shenread.core.data.source.SourceScriptSupport.headers(
            source?.let { io.shenread.core.data.source.SourceScriptSupport.source(it, sessions).getLoginHeader() },
        ) { runtime.evalJsOrThrow(it, null) } + spec.headers
        val cookie = if (source?.enabledCookieJar == true) host.getCookie(source.url, url) else ""
        // Hash sensitive headers and cookies rather than placing them in cache filenames.
        val identity = listOf(
            "book-image-v1", url, request.isCover, source?.url, source?.rawJson, source?.jsLib,
            source?.coverDecodeJs, source?.ruleContent?.imageDecode, headers.toSortedMap(), cookie,
            book?.id, book?.sourceBookUrl, book?.origin, book?.name, book?.author,
            spec.method, spec.body, spec.dnsIp, spec.followRedirects,
        ).joinToString("\u0000")
        val cacheKey = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
            .joinToString("") { "%02x".format(it) }
        PreparedBookImage(
            request, source, book, url, headers, cacheKey, spec.method.name,
            spec.body, spec.dnsIp, spec.followRedirects,
        )
    }

    override suspend fun load(image: PreparedBookImage): ByteArray = load(image, Int.MAX_VALUE)
    override suspend fun load(image: PreparedBookImage, maxBytes: Int): ByteArray = withContext(ioDispatcher) {
        require(maxBytes > 0)
        offlineFiles?.read(image)?.let {
            require(it.size <= maxBytes) { "图片超过大小限制" }
            return@withContext it
        }
        require(OfflineImageFiles.portableHash(image.url) == null) { "备份漫画图片已缺失，请重新恢复备份" }
        val bytes = if (image.url.startsWith("data:", true)) {
            require(image.url.substringBefore(',').endsWith(";base64", true)) { "不支持的图片数据格式" }
            require(image.url.substringAfter(',').length.toLong() <= maxBytes.toLong() * 2) { "图片超过大小限制" }
            Base64.getMimeDecoder().decode(image.url.substringAfter(',')).also {
                require(it.size <= maxBytes) { "图片超过大小限制" }
            }
        } else {
            val request = RequestSpec(
                image.url,
                method = HttpMethod.valueOf(image.method),
                headers = image.headers,
                body = image.body,
                dnsIp = image.dnsIp,
                followRedirects = image.followRedirects,
                cookieTag = image.source?.takeIf { it.enabledCookieJar }?.url,
            )
            checkNotNull(
                if (maxBytes ==
                    Int.MAX_VALUE
                ) {
                    host.fetchBytes(request)
                } else {
                    host.fetchBytes(request, maxBytes)
                },
            ) {
                "图片响应为空"
            }
        }
        coroutineContext.ensureActive()
        val script = if (image.request.isCover) image.source?.coverDecodeJs else image.source?.ruleContent?.imageDecode
        if (script.isNullOrBlank()) return@withContext bytes
        val runtime = runtime(image.source, image.book, image.url)
        // Legacy network covers receive an InputStream; manga and data URLs receive byte[].
        val input = if (image.request.isCover && !image.url.startsWith("data:", true)) {
            ByteArrayInputStream(bytes)
        } else {
            bytes
        }
        val decoded = try {
            runtime.evalJsOrThrow(io.shenread.core.data.source.SourceScriptSupport.script(script), input)
        } catch (error: com.script.ScriptException) {
            coroutineContext.ensureActive()
            throw IllegalStateException("图片解密失败：${error.message}", error)
        }
        check(decoded is ByteArray && decoded.isNotEmpty()) { "图片解密失败：脚本必须返回非空 byte[]" }
        require(decoded.size <= maxBytes) { "图片超过大小限制" }
        coroutineContext.ensureActive()
        decoded
    }

    private suspend fun runtime(
        source: io.shenread.core.model.source.BookSource?,
        book: io.shenread.core.model.book.Book?,
        url: String,
    ): JsRuntime = JsRuntime(host, coroutineContext = kotlinx.coroutines.currentCoroutineContext()).apply {
        bind(
            source = source?.let { io.shenread.core.data.source.SourceScriptSupport.source(it, sessions) },
            book = book,
            baseUrl = source?.url,
            cookieTag = source?.url?.takeIf {
                source.enabledCookieJar
            },
        )
        sessions?.variables(source?.url.orEmpty())?.forEach(::putVariable)
        bindImageUrl(url)
        source?.let { io.shenread.core.data.source.SourceScriptSupport.library(it, host, this) }
    }
}
