package io.shenread.core.data.source

import okio.ByteString.Companion.toByteString
import java.nio.charset.Charset

/** Decode source pages without losing legacy GBK/GB2312 HTML or the existing BOM behavior. */
internal object SourceResponseText {
    fun decode(bytes: ByteArray, responseCharset: Charset?, preferred: String?, asHex: Boolean = false): String {
        if (asHex) return bytes.toByteString().hex()
        val bom = markers.entries.firstOrNull { (_, marker) ->
            bytes.size >= marker.size && bytes.copyOfRange(0, marker.size).contentEquals(marker)
        }?.key
        val head = bytes.take(HEAD_BYTES).toByteArray().toString(Charsets.ISO_8859_1)
        val htmlCharset = if (head.trimStart().startsWith("<")) {
            META_CHARSET.find(head)?.groupValues?.get(1)?.let(::charset)
        } else {
            null
        }
        val encoding = bom ?: responseCharset ?: htmlCharset ?: preferred?.let(::charset) ?: Charsets.UTF_8
        return bytes.toString(encoding).removePrefix(BOM)
    }

    private fun charset(name: String): Charset? = runCatching { Charset.forName(name) }.getOrNull()

    private const val BOM = "\uFEFF"
    private const val HEAD_BYTES = 4096
    private val META_CHARSET = Regex("""<meta\b[^>]*charset\s*=\s*["']?([^\s"'/>;]+)""", RegexOption.IGNORE_CASE)
    private val markers = listOf("UTF-32LE", "UTF-32BE", "UTF-8", "UTF-16LE", "UTF-16BE")
        .mapNotNull(::charset).associateWith { BOM.toByteArray(it) }
}
