package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import java.io.File

/** Original document coordinates remain the identity; generated resources are private render inputs. */
internal data class EpubChunkNode(val selector: String, val id: String, var end: Int, val generated: Boolean)
internal data class EpubChunkPart(val fileName: String, val first: Int, val last: Int, val weight: Int)

internal class EpubChunkIndex(
    val href: String,
    val prefix: String,
    val nodes: List<EpubChunkNode>,
    val parts: List<EpubChunkPart>,
    val directory: File,
) {
    private val selectors = nodes.mapIndexed { index, node -> node.selector to index }.toMap()
    private val ids = nodes.mapIndexed { index, node -> node.id to index }.toMap()
    private val total = parts.sumOf { it.weight.toLong() }.coerceAtLeast(1)
    private val starts = parts.runningFold(0L) { sum, part -> sum + part.weight }.map { it.toDouble() / total }
    val renderHrefs = parts.indices.map { href + (if ('?' in href) "&" else "?") + "_shenread_part=" + it }

    fun render(location: EpubLocation): EpubLocation {
        val node = location.cssSelector?.let { selectors[canonical(EpubChunkSelectors.normalize(it))] }
            ?: location.fragments.firstNotNullOfOrNull { ids[it] }
        val candidates = if (node == null) {
            parts.indices.toList()
        } else {
            parts.indices.filter { parts[it].first <= nodes[node].end && parts[it].last >= node }
        }
        val progression = location.progression?.coerceIn(0.0, 1.0) ?: 0.0
        val at = candidates.firstOrNull { progression >= starts[it] && progression < starts[it + 1] }
            ?: candidates.firstOrNull() ?: parts.lastIndex
        val local = ((progression - starts[at]) / (starts[at + 1] - starts[at])).coerceIn(0.0, 1.0)
        return location.copy(
            href = renderHrefs[at],
            progression = local,
            position = null,
            totalProgression = null,
            cssSelector = node?.let { "#" + EpubChunkSelectors.escape(nodes[it].id) },
        )
    }

    fun original(location: EpubLocation, part: Int): EpubLocation {
        val selector = location.cssSelector
        val generated = selector?.takeIf { it.startsWith("#" + prefix) }?.substringAfter('#')
            ?.takeWhile { it.isLetterOrDigit() || it == '-' }
            ?: location.fragments.firstOrNull { it.startsWith(prefix) }
        val original = generated?.let(ids::get)?.let {
            nodes[it].selector + selector.orEmpty().substringAfter("#" + generated, "")
        } ?: selector
        return location.copy(
            href = href,
            cssSelector = original,
            fragments = location.fragments.filterNot { it.startsWith(prefix) },
            progression = starts[part] + (starts[part + 1] - starts[part]) * (location.progression ?: 0.0),
            position = null,
            totalProgression = null,
        )
    }

    private fun canonical(value: String): String = value.replace(
        Regex("""^(?:html(?::nth-of-type\(1\))?>)?body(?::nth-of-type\(1\))?"""),
        "body",
    )
}

internal object EpubChunkSelectors {
    /** CSS.escape uses short escapes; extraction uses hex escapes. Both identify the same original node. */
    fun normalize(selector: String): String = ESCAPES.replace(selector) { match ->
        val point = match.groupValues[1].takeIf { it.isNotEmpty() }?.toIntOrNull(HEX_RADIX)
            ?: match.groupValues[2].firstOrNull()?.code ?: 0
        if (point in 'a'.code..'z'.code || point in 'A'.code..'Z'.code || point == '_'.code ||
            point == '-'.code || point in MIN_NON_ASCII..Character.MAX_CODE_POINT
        ) {
            String(Character.toChars(point))
        } else {
            92.toChar() + point.toString(HEX_RADIX) + " "
        }
    }

    fun escape(value: String): String = buildString {
        for ((index, character) in value.withIndex()) {
            val digit = character in '0'..'9' && index > 0 && !(index == 1 && value[0] == '-')
            if (character.isLetter() || character == '_' || character == '-' || character.code >= MIN_NON_ASCII ||
                digit
            ) {
                append(character)
            } else {
                append(92.toChar()).append(character.code.toString(HEX_RADIX)).append(' ')
            }
        }
    }
    private const val MIN_NON_ASCII = 128
    private const val HEX_RADIX = 16
    private val ESCAPES = Regex("""\\([0-9a-fA-F]{1,6})(?:[ \t\r\n\u000C])?|\\(.)""")
}
