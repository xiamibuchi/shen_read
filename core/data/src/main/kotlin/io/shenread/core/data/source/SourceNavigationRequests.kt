package io.shenread.core.data.source

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.net.URLDecoder
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed interface SourceNavigationCommand {
    data class External(val url: String, val mimeType: String?, val sourceKey: String?) : SourceNavigationCommand
    data class AddBook(val url: String, val sourceKey: String?) : SourceNavigationCommand
    data class Import(val url: String) : SourceNavigationCommand
}
data class SourceNavigationRequest(val command: SourceNavigationCommand, val id: String = UUID.randomUUID().toString())
data class SourceNavigationDestination(val bookId: String, val read: Boolean = false)

@Singleton
class SourceNavigationRequests @Inject constructor() {
    private val pending = MutableStateFlow<SourceNavigationRequest?>(null)
    val request = pending.asStateFlow()
    private val target = MutableStateFlow<SourceNavigationDestination?>(null)
    val destination = target.asStateFlow()

    @Volatile private var foreground = false
    fun setForeground(value: Boolean) {
        foreground = value
    }
    fun submit(command: SourceNavigationCommand) {
        check(foreground) { "请返回应用前台，再执行书源跳转" }
        check(pending.compareAndSet(null, SourceNavigationRequest(command))) { "请先完成或关闭当前书源跳转" }
    }
    fun openUrl(url: String, mimeType: String?, sourceKey: String?) = submit(parse(url, mimeType, sourceKey))
    fun addBook(url: String, sourceKey: String?) {
        requireHttp(url)
        submit(SourceNavigationCommand.AddBook(url, sourceKey))
    }
    fun finish(id: String) {
        pending.value?.takeIf { it.id == id }?.let { pending.compareAndSet(it, null) }
    }
    fun navigate(bookId: String, read: Boolean = false) {
        target.value = SourceNavigationDestination(bookId, read)
    }
    fun consumed(destination: SourceNavigationDestination) {
        target.compareAndSet(destination, null)
    }

    companion object {
        private const val MAX_URL = 64 * 1024
        fun requireHttp(url: String) {
            require(URI(url).scheme?.lowercase() in setOf("http", "https")) { "图书地址必须是 HTTP(S)" }
        }
        fun parse(url: String, mimeType: String?, sourceKey: String?): SourceNavigationCommand {
            require(url.length < MAX_URL) { "跳转地址过长" }
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase()
            require(scheme != null && scheme !in setOf("file", "content", "data", "javascript", "android.resource")) {
                "不支持此跳转地址"
            }
            if (scheme !in setOf("legado", "yuedu")) return SourceNavigationCommand.External(url, mimeType, sourceKey)
            val query = uri.rawQuery.orEmpty().split('&').associate { pair ->
                val parts = pair.split('=', limit = 2)
                URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts.getOrNull(1).orEmpty(), "UTF-8")
            }
            val value = query["src"] ?: query["bookUrl"] ?: query["url"] ?: error("导入链接缺少 src／bookUrl")
            requireHttp(value)
            return when {
                uri.path == "/addToBookshelf" || uri.host == "book" ->
                    SourceNavigationCommand.AddBook(value, query["origin"] ?: query["sourceUrl"] ?: sourceKey)

                uri.path == "/bookSource" || uri.host.equals("booksource", true) ->
                    SourceNavigationCommand.Import(
                        "yuedu://booksource/importonline?src=" + java.net.URLEncoder.encode(value, "UTF-8"),
                    )

                else -> error("不支持的阅读导入类型：${uri.path}")
            }
        }
    }
}
