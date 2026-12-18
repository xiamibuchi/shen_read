@file:Suppress("MagicNumber") // WebDAV status codes, binary signatures and bounded transport/crypto sizes.

package io.shenread.core.data.remotelibrary

import io.shenread.core.model.book.LibraryEntry
import okhttp3.HttpUrl
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory

/** Bounded Depth:1 listing; hrefs are resolved once and must remain under this library root. */
internal object DavListing {
    val extensions =
        setOf("txt", "text", "epub", "pdf", "mobi", "azw", "azw3", "azw4", "zip", "cbz", "cbr", "rar", "7z", "cb7")
    fun resolve(root: HttpUrl, path: String): HttpUrl {
        require(!path.startsWith('/') && !path.contains('\\')) { "书库路径无效" }
        val url = requireNotNull(root.resolve(path)) { "书库路径无效" }
        require(inside(root, url)) { "远程地址超出书库根目录" }
        require(url.query == null && url.fragment == null && url.username.isEmpty() && url.password.isEmpty()) {
            "书库文件地址无效"
        }
        return url
    }

    fun inside(root: HttpUrl, url: HttpUrl) = root.scheme == url.scheme && root.host == url.host &&
        root.port == url.port && url.encodedPath.startsWith(root.encodedPath)

    @Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements") // Skip incomplete DAV property groups.
    fun parse(root: HttpUrl, requested: HttpUrl, bytes: ByteArray): List<LibraryEntry> {
        require(bytes.size <= 16 * 1024 * 1024) { "目录过大，请选择更具体的书库目录" }
        val xml = bytes.toString(Charsets.UTF_8)
        require(!Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(xml)) { "WebDAV XML 无效" }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences =
                false
        }
        val builder = factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> throw IllegalArgumentException("WebDAV XML 不允许外部实体") }
        }
        val document = builder.parse(ByteArrayInputStream(bytes))
        val responses = document.getElementsByTagNameNS("DAV:", "response")
        require(responses.length <= 20001) { "目录项目超过 20000，请缩小书库目录" }
        val result = linkedMapOf<String, LibraryEntry>()
        for (i in 0 until responses.length) {
            val response = responses.item(i) as Element
            val href = response.value("href") ?: continue
            val url = requested.resolve(href) ?: continue
            require(inside(root, url)) { "服务器返回了书库根目录之外的文件" }
            if (url.encodedPath.trimEnd('/') == requested.encodedPath.trimEnd('/')) continue
            val propstats = response.getElementsByTagNameNS("DAV:", "propstat")
            val props = (0 until propstats.length).map { propstats.item(it) as Element }
                .firstOrNull { it.value("status")?.contains(" 200 ") == true } ?: continue
            val directory = props.getElementsByTagNameNS("DAV:", "collection").length > 0
            val path = url.encodedPath.removePrefix(root.encodedPath).let {
                if (directory) it.trimEnd('/') + "/" else it
            }
            val name = props.value("displayname")?.takeIf { it.isNotBlank() }
                ?: url.pathSegments.lastOrNull { it.isNotEmpty() }.orEmpty()
            if (!directory && name.substringAfterLast('.', "").lowercase(Locale.ROOT) !in extensions) continue
            val modified = props.value("getlastmodified")?.let { value ->
                runCatching {
                    SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("GMT")
                    }.parse(value)?.time
                }.getOrNull()
            } ?: 0
            result[path] = LibraryEntry(
                path,
                name,
                directory,
                props.value("getcontentlength")?.toLongOrNull() ?: -1,
                modified,
                props.value("getetag"),
            )
        }
        return result.values.toList()
    }

    private fun Element.value(name: String): String? = getElementsByTagNameNS("DAV:", name).item(0)?.textContent?.trim()
}
