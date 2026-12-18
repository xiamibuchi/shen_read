@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.shenread.core.epub

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.getOrElse
import java.net.URI

/** Owned, bounded resource descriptors. Native publication and resource handles never cross the adapter. */
data class EpubWebResource(val href: String, val mediaType: String)
data class EpubWebAsset(val href: String, val mediaType: String, val bytes: ByteArray)

/** Only local members declared by the active publication can be read by a browser. */
internal object EpubWebResources {
    private const val MAX_MANIFEST = 20_000
    private const val MAX_ASSET = 8 * 1024 * 1024
    private const val MAX_TEXT = 4 * 1024 * 1024
    private val types = setOf(
        "application/xhtml+xml", "text/html", "text/css", "image/svg+xml", "image/png", "image/jpeg",
        "image/gif", "image/webp", "image/avif", "font/woff", "font/woff2", "font/ttf", "font/otf",
        "application/font-woff", "application/vnd.ms-opentype", "application/x-font-ttf",
        "application/x-font-opentype", "application/vnd.ms-fontobject",
    )

    fun manifest(publication: Publication): List<EpubWebResource> {
        val members = (publication.readingOrder + publication.resources).mapNotNull { link ->
            val href = canonicalHref(link.href.toString()) ?: return@mapNotNull null
            val type = link.mediaType?.toString()?.substringBefore(';')?.lowercase() ?: return@mapNotNull null
            EpubWebResource(href, type).takeIf { type in types }
        }
        require(members.size <= MAX_MANIFEST) { "EPUB 清单资源过多" }
        require(members.map { it.href }.distinct().size == members.size) { "EPUB 资源地址重复，无法安全读取" }
        return members
    }

    suspend fun read(publication: Publication, href: String): EpubWebAsset {
        val path = requireNotNull(canonicalHref(href)) { "EPUB 资源地址无效" }
        val declared = manifest(publication).singleOrNull { it.href == path }
        requireNotNull(declared) { "资源不在当前 EPUB 修订清单中" }
        val link = requireNotNull(
            (publication.readingOrder + publication.resources).singleOrNull {
                canonicalHref(it.href.toString()) == path
            },
        ) { "EPUB 资源已不存在" }
        val resource = requireNotNull(publication.get(link)) { "EPUB 资源暂时无法读取" }
        try {
            val textResource = declared.mediaType in setOf("text/css", "text/html", "application/xhtml+xml")
            val limit = if (textResource) MAX_TEXT else MAX_ASSET
            val length = resource.length().getOrElse { error("EPUB 资源长度无法验证") }
            require(length in 0..limit.toLong()) { "EPUB 资源超过单次读取限制" }
            currentCoroutineContext().ensureActive()
            val bytes = resource.read(0L..limit.toLong()).getOrElse { error("EPUB 资源读取失败") }
            require(bytes.size <= limit) { "EPUB 资源超过单次读取限制" }
            currentCoroutineContext().ensureActive()
            return EpubWebAsset(path, declared.mediaType, bytes)
        } finally {
            resource.close()
        }
    }

    fun canonicalHref(value: String): String? = runCatching {
        require(value.isNotBlank() && value.length <= MAX_HREF && value.none { it.code < CONTROL_LIMIT })
        val uri = URI(value)
        require(!uri.isAbsolute && uri.rawAuthority == null && uri.rawQuery == null && uri.rawFragment == null)
        val decoded = requireNotNull(uri.path)
        require(!decoded.startsWith('/') && '\\' !in decoded && ':' !in decoded && '%' !in decoded)
        val path = decoded.split('/')
        require(path.none { it == ".." || it == "." || it.isEmpty() })
        URI(null, null, decoded, null).toASCIIString()
    }.getOrNull()

    private const val MAX_HREF = 4096
    private const val CONTROL_LIMIT = 32
}
