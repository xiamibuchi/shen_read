package io.shenread.core.data.source

import com.google.gson.GsonBuilder
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.model.source.ContentQuery
import io.shenread.core.model.source.ContentSource
import io.shenread.core.model.source.SubscriptionArticle
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.CancellationException
import java.net.URI
import javax.inject.Inject

data class ContentDebugResult(val text: String, val source: ContentSource, val article: SubscriptionArticle? = null)

/** A fresh execution context uses real request/session behavior but never writes article records. */
class ContentSourceDiagnostics @Inject constructor(
    private val host: HostServices,
    private val sessions: SourceSessionRepository,
    private val limiter: SourceRateLimiter,
) {
    private val responsePreviewLimit = 4000

    // Preserve failed request context; cancellation still propagates.
    @Suppress("TooGenericExceptionCaught")
    suspend fun run(
        source: ContentSource,
        query: ContentQuery,
        mode: String,
        articleUrl: String?,
    ): ContentDebugResult {
        val trace = mutableListOf<String>()
        var responsePreview = ""
        val traced = object : HostServices by host {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                val start = System.currentTimeMillis()
                val response = host.fetch(spec)
                val uri = URI(spec.url)
                trace += "${spec.method} ${uri.scheme}://${uri.host}${uri.path} → HTTP ${response.statusCode}" +
                    " · ${System.currentTimeMillis() - start} ms · 请求头 ${spec.headers.keys.joinToString()}"
                responsePreview = response.body.orEmpty().take(responsePreviewLimit)
                return response
            }
        }
        val parser = ContentSourceParser(traced, sessions, limiter)
        val pretty = GsonBuilder().setPrettyPrinting().create()
        var preview: SubscriptionArticle? = null
        val result = try {
            when (mode) {
                "分类" -> pretty.toJson(parser.categories(source))

                "正文" -> {
                    val article = articleUrl?.takeIf(String::isNotBlank)?.let {
                        val url = ContentSourceParser.absolute(source.sourceUrl, it)
                        SubscriptionArticle(
                            ContentSourceParser.key(source.sourceUrl, url),
                            source.sourceUrl,
                            "正文预览",
                            url,
                        )
                    } ?: parser.page(source, query = query).articles.firstOrNull() ?: error("列表未匹配文章")
                    preview = article.copy(content = parser.content(source, article))
                    preview.content.orEmpty()
                }

                else -> {
                    val first = parser.page(source, query = query)
                    val page = if (mode == "下一页") {
                        parser.page(
                            source,
                            requireNotNull(first.nextUrl) { "没有下一页，请检查分页规则或列表结果" },
                            query.copy(page = query.page + 1),
                        )
                    } else {
                        first
                    }
                    "保留 ${page.articles.size} 篇文章\n" + pretty.toJson(page)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            "执行失败：${failure.message}"
        }
        val text = buildString {
            appendLine(mode)
            appendLine(trace.joinToString("\n"))
            appendLine()
            appendLine("解析结果")
            appendLine(result)
            appendLine()
            appendLine("响应摘要（最多 $responsePreviewLimit 字符）")
            append(responsePreview)
        }
        return ContentDebugResult(text, source, preview)
    }
}
