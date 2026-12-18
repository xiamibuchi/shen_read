package io.shenread.core.pdf

import java.text.Normalizer

/** One BMP code unit in, one out: native character offsets never move. */
internal object PdfCjkCompatibility {
    private val replacements = buildMap {
        for (range in listOf(KANGXI_START..KANGXI_END, COMPATIBILITY_START..COMPATIBILITY_END)) {
            for (code in range) {
                val source = code.toChar()
                val normalized = Normalizer.normalize(source.toString(), Normalizer.Form.NFKC)
                if (normalized.length == 1 && !Character.isSurrogate(normalized[0]) && normalized[0] != source) {
                    put(source, normalized[0])
                }
            }
        }
    }
    private val affected = replacements.keys + replacements.values

    fun applies(query: String): Boolean = query.any { it in affected }

    fun fold(character: Char): Char = replacements[character] ?: character

    fun fold(value: String): String = value.map(::fold).joinToString("")

    fun read(count: Int, checkCancelled: () -> Unit, character: (Int) -> Char): String {
        val buffer = CharArray(count) { index ->
            if (index % CANCELLATION_INTERVAL == 0) checkCancelled()
            fold(character(index))
        }
        checkCancelled()
        return String(buffer)
    }

    private const val KANGXI_START = 0x2F00
    private const val KANGXI_END = 0x2FD5
    private const val COMPATIBILITY_START = 0xF900
    private const val COMPATIBILITY_END = 0xFAFF
    private const val CANCELLATION_INTERVAL = 256
}
