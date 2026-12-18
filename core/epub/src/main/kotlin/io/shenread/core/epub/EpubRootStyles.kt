package io.shenread.core.epub

import org.readium.r2.shared.publication.Manifest
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.Container
import org.readium.r2.shared.util.file.FileResource
import org.readium.r2.shared.util.resource.Resource
import java.io.File
import java.net.URI
import java.nio.charset.Charset
import java.util.UUID
import java.util.zip.ZipFile

internal const val EPUB_ROOT_STYLE_ATTRIBUTE = "data-shenread-author-root-style"

/** Readium 3.4 adds a root style attribute without merging an existing one in XHTML. */
internal class EpubRootStyles(cache: File, private val source: File, private val check: () -> Unit) {
    private val directory = File(cache, "epub-root-styles-" + UUID.randomUUID())
    private val aliases = mutableMapOf<String, File>()

    fun prepare(manifest: Manifest) {
        ZipFile(source).use { zip ->
            manifest.readingOrder.mapNotNull { resourcePath(it.href.toString()) }.distinct().forEach { path ->
                check()
                val entry = zip.getEntry(path) ?: return@forEach
                zip.getInputStream(entry).use { input ->
                    val prefix = input.readEpubPrefix(MAX_PREFIX_BYTES)
                    val rewritten = renameRootStyle(prefix)
                    if (rewritten === prefix) return@forEach
                    kotlin.check(directory.isDirectory || directory.mkdirs()) { "无法准备 EPUB 原书样式" }
                    val file = File(directory, aliases.size.toString() + ".xhtml")
                    file.outputStream().use { output ->
                        output.write(rewritten)
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            check()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                    aliases[path] = file
                }
            }
        }
    }

    fun wrap(delegate: Container<Resource>): Container<Resource> = object : Container<Resource> {
        override val entries get() = delegate.entries
        override fun get(url: Url): Resource? =
            aliases[resourcePath(url.toString())]?.let(::FileResource) ?: delegate[url]
        override fun close() {
            try {
                delegate.close()
            } finally {
                clear()
            }
        }
    }

    fun clear() {
        aliases.clear()
        directory.deleteRecursively()
    }

    private fun resourcePath(value: String): String? = runCatching {
        URI(value).normalize().path?.removePrefix("/")
    }.getOrNull()

    companion object {
        private const val MAX_PREFIX_BYTES = 16 * 1024
        private const val COPY_BUFFER_BYTES = 8192
        private const val BOM_FF = 0xff
        private const val BOM_FE = 0xfe
        private val ROOT =
            Regex("""<!--[\s\S]*?-->|<\?[\s\S]*?\?>|<html\b(?:[^'">]|"[^"]*"|'[^']*')*>""", RegexOption.IGNORE_CASE)

        /** Decode only a bounded header; ISO-8859-1 preserves every original UTF-8 byte. */
        internal fun renameRootStyle(prefix: ByteArray): ByteArray {
            val charset = prefixCharset(prefix)
            if (charset != Charsets.ISO_8859_1 && prefix.size % 2 != 0) return prefix
            val text = prefix.toString(charset)
            val root =
                ROOT.findAll(text).firstOrNull { it.value.startsWith("<html", ignoreCase = true) } ?: return prefix
            val name = styleAttribute(root.value) ?: return prefix
            return text.replaceRange(
                root.range.first + name.first,
                root.range.first + name.last + 1,
                EPUB_ROOT_STYLE_ATTRIBUTE,
            ).toByteArray(charset)
        }

        private fun prefixCharset(bytes: ByteArray): Charset = when {
            bytes.size >= 2 && bytes[0] == BOM_FF.toByte() && bytes[1] == BOM_FE.toByte() -> Charsets.UTF_16LE
            bytes.size >= 2 && bytes[0] == BOM_FE.toByte() && bytes[1] == BOM_FF.toByte() -> Charsets.UTF_16BE
            else -> Charsets.ISO_8859_1
        }

        private fun styleAttribute(tag: String): IntRange? {
            var at = "<html".length
            while (at < tag.lastIndex) {
                at = skipWhitespace(tag, at)
                val start = at
                while (at < tag.lastIndex && !tag[at].isWhitespace() && tag[at] !in "=/>") at++
                if (at == start) return null
                val name = start until at
                at = skipWhitespace(tag, at)
                if (at >= tag.lastIndex || tag[at] != '=') continue
                at++
                at = skipWhitespace(tag, at)
                if (tag.substring(name).equals("style", ignoreCase = true)) return name
                if (at < tag.lastIndex && tag[at] in "\"'") {
                    val quote = tag[at++]
                    at = tag.indexOf(quote, at).takeIf { it >= 0 }?.plus(1) ?: return null
                } else {
                    while (at < tag.lastIndex && !tag[at].isWhitespace() && tag[at] != '>') at++
                }
            }
            return null
        }

        private fun skipWhitespace(tag: String, start: Int): Int {
            var at = start
            while (at < tag.lastIndex && tag[at].isWhitespace()) at++
            return at
        }
    }
}
