package io.shenread.core.epub

import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import java.io.File

/** One prepared DOM at a time; repeated wrapper nodes do not create artificial text boundaries. */
internal object ChunkedEpubTextSearch {
    suspend fun scan(
        index: EpubChunkIndex,
        base: EpubLocation,
        query: BookSearchQuery,
        onMatch: suspend (BoundedEpubMatcher.Match) -> Boolean,
    ): Boolean {
        val text = EpubSearchText(base, BoundedEpubMatcher(query), onMatch)
        val scanner = Scanner(index, text)
        for ((part, resource) in index.parts.withIndex()) {
            currentCoroutineContext().ensureActive()
            val file = File(index.directory, resource.fileName)
            require(file.length() <= MAX_RESOURCE_BYTES) { "搜索分块过大，暂时无法安全读取" }
            text.location = index.original(base.copy(href = index.renderHrefs[part], progression = 0.0), part)
            text.sourcePart = part
            val body = file.inputStream().use { Jsoup.parse(it, "UTF-8", base.href).body() }
            if (!scanner.read(body) || !text.flush(boundary = false)) return false
        }
        return scanner.finish()
    }

    // The logical stack contains no DOM nodes: an ancestor spanning all parts must not retain an old DOM.
    private data class Path(val ordinal: Int, val selector: String, val block: Boolean, val breakBefore: Boolean)
    private class Frame(val path: Path, element: Element) {
        val nodes = element.childNodes().iterator()
    }

    private class Scanner(private val index: EpubChunkIndex, private val text: EpubSearchText) {
        private val logical = mutableListOf<Path>()
        private var lastOrdinal = -1

        suspend fun read(body: Element): Boolean {
            val frames = ArrayDeque<Frame>()
            if (!enter(body, frames)) return false
            while (frames.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val frame = frames.last()
                if (!frame.nodes.hasNext()) {
                    // Defer closing wrappers: the next file may continue inside the same original element.
                    frames.removeLast()
                } else {
                    when (val node = frame.nodes.next()) {
                        is TextNode -> {
                            if (!align(frames.map { it.path }) || !text.append(node.wholeText)) return false
                        }

                        is Element -> if (!enter(node, frames)) return false
                    }
                }
            }
            return true
        }

        suspend fun finish(): Boolean = align(emptyList()) && text.flush(boundary = true)

        private suspend fun enter(element: Element, frames: ArrayDeque<Frame>): Boolean {
            val parents = frames.map { it.path }
            if (element.normalName() in IGNORED || element.hasAttr("hidden") || element.attr("aria-hidden") == "true") {
                return align(parents)
            }
            val ordinal = requireNotNull(element.attr("data-shenread-original-node").toIntOrNull())
            val original = requireNotNull(index.nodes.getOrNull(ordinal))
            require(element.id() == original.id) { "搜索分块的定位信息已损坏" }
            val path = Path(ordinal, original.selector, element.isBlock, element.normalName() == "br")
            if (ordinal > lastOrdinal) {
                if (!align(parents) || !open(path)) return false
                lastOrdinal = ordinal
            } else {
                require(logical.any { it.ordinal == ordinal }) { "搜索分块的节点顺序已损坏" }
            }
            frames.addLast(Frame(path, element))
            return true
        }

        private suspend fun align(path: List<Path>): Boolean {
            var common = 0
            while (common < minOf(logical.size, path.size) && logical[common].ordinal == path[common].ordinal) common++
            while (logical.size > common) {
                if (logical.removeAt(logical.lastIndex).block) {
                    if (!text.flush(boundary = true)) return false
                    text.selector = logical.lastOrNull { it.block }?.selector ?: "body"
                }
            }
            for (node in path.drop(common)) if (!open(node)) return false
            return true
        }

        private suspend fun open(node: Path): Boolean {
            if ((node.block || node.breakBefore) && !text.flush(boundary = true)) return false
            if (node.block) text.selector = node.selector
            logical += node
            return true
        }
    }

    private const val MAX_RESOURCE_BYTES = 16L * 1024 * 1024
    private val IGNORED = setOf("script", "style", "template", "noscript")
}
