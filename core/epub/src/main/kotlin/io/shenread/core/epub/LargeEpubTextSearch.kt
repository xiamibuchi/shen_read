package io.shenread.core.epub

import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** App-owned search extractor. One DOM, a depth stack and 4 KiB text windows; never a growing prefix. */
internal object LargeEpubTextSearch {
    suspend fun scan(
        bytes: ByteArray,
        base: EpubLocation,
        query: BookSearchQuery,
        onMatch: suspend (BoundedEpubMatcher.Match) -> Boolean,
    ): Boolean {
        currentCoroutineContext().ensureActive()
        val body = bytes.inputStream().use { Jsoup.parse(it, null, base.href) }.body()
        return Scanner(base, BoundedEpubMatcher(query), onMatch).read(body)
    }

    private class Frame(val element: Element, val selector: String) {
        val nodes = element.childNodes().iterator()
        val counts = mutableMapOf<String, Int>()
    }

    private class Scanner(
        base: EpubLocation,
        matcher: BoundedEpubMatcher,
        onMatch: suspend (BoundedEpubMatcher.Match) -> Boolean,
    ) {
        private val frames = ArrayDeque<Frame>()
        private val text = EpubSearchText(base, matcher, onMatch)

        suspend fun read(body: Element): Boolean {
            frames.addLast(Frame(body, "body"))
            while (frames.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val parent = frames.last()
                if (!parent.nodes.hasNext()) {
                    val left = frames.removeLast()
                    if (left.element.isBlock) {
                        if (!text.flush(boundary = true)) return false
                        text.selector = frames.lastOrNull { it.element.isBlock }?.selector ?: "body"
                    }
                } else {
                    when (val node: Node = parent.nodes.next()) {
                        is TextNode -> if (!text.append(node.wholeText)) return false
                        is Element -> if (!enter(node, parent)) return false
                    }
                }
            }
            return text.flush(boundary = true)
        }

        private suspend fun enter(node: Element, parent: Frame): Boolean {
            val name = node.normalName()
            val nth = (parent.counts[name] ?: 0) + 1
            parent.counts[name] = nth
            if (name in IGNORED || node.hasAttr("hidden") || node.attr("aria-hidden") == "true") return true
            if ((node.isBlock || name == "br") && !text.flush(boundary = true)) return false
            val anchor = node.id().takeIf { it.isNotBlank() }?.let { "#" + escape(it) }
                ?: parent.selector + ">" + escape(name) + ":nth-of-type(" + nth + ")"
            if (node.isBlock) text.selector = anchor
            frames.addLast(Frame(node, anchor))
            return true
        }
    }

    // Build stable selectors without querying the whole document to check every ID's uniqueness.
    private fun escape(value: String): String = buildString {
        for ((index, character) in value.withIndex()) {
            val digitAllowed = character in '0'..'9' && index > 0 && !(index == 1 && value[0] == '-')
            if (plainIdentifierCharacter(character) || digitAllowed) {
                append(character)
            } else {
                append(BACKSLASH.toChar()).append(character.code.toString(HEX_RADIX)).append(' ')
            }
        }
    }

    private fun plainIdentifierCharacter(character: Char): Boolean =
        character in 'a'..'z' || character in 'A'..'Z' || character == '_' || character == '-' ||
            character.code >= MIN_NON_ASCII

    private const val BACKSLASH = 92
    private const val HEX_RADIX = 16
    private const val MIN_NON_ASCII = 128
    private val IGNORED = setOf("script", "style", "template", "noscript")
}
