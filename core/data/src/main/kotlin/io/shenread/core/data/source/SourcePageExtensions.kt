package io.shenread.core.data.source

import com.google.gson.Gson
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import kotlinx.coroutines.runBlocking

/** Explicit dispatch keeps file and navigation semantics identical for page calls and java.run. */
internal class SourcePageExtensions(
    private val host: HostServices,
    private val source: BookSource,
    private val baseUrl: String,
    private val context: kotlin.coroutines.CoroutineContext,
    private val files: () -> SourcePageFiles?,
) {
    fun call(method: String, args: List<String>): String {
        fun arg(index: Int): String = args.getOrNull(index).orEmpty()
        return when (method) {
            "openUrl" -> {
                host.openSourceUrl(
                    java.net.URI(baseUrl).resolve(arg(0)).toString(),
                    arg(1).ifBlank {
                        null
                    },
                    source.url,
                )
                ""
            }

            "addBook" -> {
                host.addSourceBook(absolute(arg(0)), source.url)
                ""
            }

            "startBrowser", "showBrowser" -> {
                navigate(method, args)
                ""
            }

            "startBrowserAwait" -> runBlocking(context) {
                val url = absolute(arg(0))
                val result = host.startBrowserAwait(url, arg(1), arg(3).ifBlank { null }, cookieTag())
                    ?: error("书源网页已取消")
                val fetched = if (arg(2) != "false") {
                    host.fetch(
                        io.shenread.engine.url.RequestSpec(url, cookieTag = cookieTag()),
                    )
                } else {
                    result
                }
                Gson().toJson(fetched)
            }

            else -> fileCall(method, args)
        }
    }

    private fun fileCall(method: String, args: List<String>): String {
        val storage = requireNotNull(files()) { "此环境没有网页文件存储" }
        val first = args.firstOrNull().orEmpty()
        return when (method) {
            "cacheFile" -> storage.cache(fileUrl(first), args.getOrNull(1)?.toLongOrNull() ?: 0)

            "downloadFile" -> if (args.size == 1) {
                storage.download(fileUrl(first))
            } else {
                storage.download(fileUrl(args[1]), first)
            }

            "importScript" -> if (first.startsWith("http")) storage.cache(first, 0) else storage.text(first)

            "readTxtFile" -> storage.text(first, args.getOrNull(1)?.ifBlank { "UTF-8" } ?: "UTF-8")

            "readFile" -> Gson().toJson(storage.read(first)?.map(Byte::toInt))

            "deleteFile" -> storage.delete(first).toString()

            "getTxtInFolder" -> storage.folderText(first)

            "unzipFile", "unrarFile", "un7zFile", "unArchiveFile" -> SourcePageArchives(storage, context).unpack(first)

            "getZipByteArrayContent", "getRarByteArrayContent", "get7zByteArrayContent" ->
                Gson().toJson(
                    SourcePageArchives(storage, context).bytes(first, args.getOrNull(1).orEmpty())?.map(Byte::toInt),
                )

            "getZipStringContent", "getRarStringContent", "get7zStringContent" ->
                SourcePageArchives(storage, context).text(first, args.getOrNull(1).orEmpty(), args.getOrNull(2))

            "getFile" -> Gson().toJson(
                mapOf(
                    "path" to first,
                    "exists" to storage.exists(first),
                    "length" to storage.length(first),
                ),
            )

            else -> error("尚未支持网页 Java 方法：$method")
        }
    }

    private fun navigate(method: String, args: List<String>) {
        fun arg(index: Int): String? = args.getOrNull(index)?.takeIf(String::isNotBlank)
        val url = absolute(args.firstOrNull().orEmpty())
        val html = if (method == "showBrowser") {
            arg(1)
        } else if (method == "startBrowser") {
            arg(2)
        } else {
            null
        }
        val savePath = if (method == "showBrowser") {
            arg(3)?.let {
                // SourceBrowserHost saves relative to filesDir; never accept arbitrary private paths from a page.
                requireNotNull(files()) { "此环境没有网页文件存储" }.fileValue(it).exists()
                val root = requireNotNull(host.pageFileRoot(source.url))
                "source-web/${java.io.File(root).name}/${it.trimStart('/')}"
            }
        } else {
            null
        }
        host.openBrowser(
            url,
            if (method == "startBrowser") arg(1) ?: source.name else source.name,
            html,
            cookieTag(),
            if (method == "showBrowser") arg(2) else null,
            savePath,
        )
    }

    private fun absolute(url: String): String {
        val uri = java.net.URI(baseUrl).resolve(url)
        require(uri.scheme in setOf("http", "https")) { "网页导航仅支持 HTTP(S) 地址" }
        return uri.toString()
    }
    private fun fileUrl(url: String): String {
        val match = Regex("""\s*,\s*(?=\{)""").find(url) ?: return absolute(url)
        return absolute(url.substring(0, match.range.first)) + url.substring(match.range.first)
    }
    private fun cookieTag(): String? = source.url.takeIf { source.enabledCookieJar }
}
