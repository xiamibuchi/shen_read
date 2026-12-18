package io.shenread.core.epub

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.parser.Parser
import org.jsoup.parser.StreamParser
import java.io.File
import java.io.Reader
import java.util.IdentityHashMap
import java.util.UUID

/** Progressive jsoup parser: detach each complete semantic block rather than retaining a chapter DOM. */
internal class EpubChunkDocument(
    private val directory: File,
    private val filePrefix: String,
    private val check: () -> Unit,
    private val targetCharacters: Int = TARGET_CHARACTERS,
    private val allowHead: (Element) -> Boolean = { true },
    private val maxWrittenBytes: Long = MAX_WRITTEN_BYTES,
) {
    private val prefix = "shenread-node-" + UUID.randomUUID() + "-"
    private val nodes = mutableListOf<EpubChunkNode>()
    private val registered = IdentityHashMap<Element, Int>()
    private val originalIds = mutableSetOf<String>()
    private val counts = mutableMapOf<Int, MutableMap<String, Int>>()
    private val parts = mutableListOf<EpubChunkPart>()
    private var head: Element? = null
    private var html: Element? = null
    private var writer: PartWriter? = null
    private var first = Int.MAX_VALUE
    private var last = 0
    private var weight = 0
    private var totalWritten = 0L
    private var selectorCharacters = 0L

    fun split(reader: Reader, href: String): EpubChunkIndex? {
        StreamParser(Parser.htmlParser()).use { parser ->
            parser.parse(reader, href)
            parser.document().outputSettings().prettyPrint(false).syntax(Document.OutputSettings.Syntax.xml)
            val iterator = parser.stream().iterator()
            while (iterator.hasNext()) {
                check()
                consume(iterator.next())
            }
        }
        flush()
        if (parts.size < 2) return null
        return EpubChunkIndex(href, prefix, nodes.toList(), parts.toList(), directory)
    }

    private fun consume(element: Element) {
        val name = element.normalName()
        if (name == "head") {
            require(allowHead(element)) { "此章节样式依赖完整兄弟结构，保留原始排版" }
            head = element.clone()
            html = element.parent()?.shallowClone()
            html?.takeIf { it.hasAttr("style") }?.let { root ->
                root.attr(EPUB_ROOT_STYLE_ATTRIBUTE, root.attr("style"))
                root.removeAttr("style")
            }
            return
        }
        if (name == "html" || element.closest("body") == null) return
        val ancestors = element.parents().takeWhile { it.normalName() != "html" }.reversed()
        if (ancestors.any { it.normalName() !in CONTAINERS }) return
        // Direct text, including text before a nested section, must not disappear during detachment.
        ancestors.zip(ancestors.drop(1) + listOf(element)).forEach { (parent, child) -> leading(parent, child) }
        if (name in CONTAINERS) {
            leading(element, null)
            val ordinal = register(element)
            if (nodes[ordinal].end < ordinal) append(element, ancestors)
            nodes[ordinal].end = (nodes.size - 1).coerceAtLeast(ordinal)
            counts.remove(ordinal)
        } else {
            annotate(element)
            append(element, ancestors)
        }
        element.remove()
        element.getAllElements().forEach(registered::remove)
    }

    private fun leading(parent: Element, until: Node?) {
        while (parent.childNodeSize() > 0) {
            val child = parent.childNode(0)
            if (child === until) return
            // Completed element blocks have already been emitted and removed.
            if (child is Element) return
            if (child.outerHtml().isNotEmpty()) {
                append(
                    child,
                    parent.parents().takeWhile { it.normalName() != "html" }.reversed() + listOf(parent),
                )
            }
            child.remove()
        }
    }

    private fun annotate(root: Element) {
        val stack = ArrayDeque<Pair<Element, Boolean>>()
        val visited = java.util.Collections.newSetFromMap(IdentityHashMap<Element, Boolean>())
        stack.addLast(root to false)
        while (stack.isNotEmpty()) {
            check()
            val (element, leaving) = stack.removeLast()
            check(leaving || visited.add(element)) {
                "EPUB 节点遍历发生循环：" + root.normalName() + "/" + element.normalName() + ",nodes=" + nodes.size
            }
            val ordinal = register(element)
            if (leaving) {
                nodes[ordinal].end = nodes.lastIndex
                counts.remove(ordinal)
            } else {
                stack.addLast(element to true)
                element.children().asReversed().forEach { stack.addLast(it to false) }
            }
        }
    }

    private fun register(element: Element): Int {
        registered[element]?.let { return it }
        require(EpubChunkStyles.safeCss(element.attr("style"))) { "此章节包含跨块定位样式，保留原始排版" }
        require(element.normalName() != "script") { "脚本章节保留原始排版" }
        require(nodes.size < MAX_NODES) { "章节结构过于复杂，无法安全分块" }
        val parent = element.parent()?.takeUnless { it.normalName() == "html" }
        val parentIndex = parent?.let(::register)
        val name = element.normalName()
        val siblings = counts.getOrPut(parentIndex ?: -1) { mutableMapOf() }
        val nth = (siblings[name] ?: 0) + 1
        siblings[name] = nth
        val originalId = element.id()
        require(originalId.isBlank() || originalIds.add(originalId)) { "章节包含重复标识，保留原始排版" }
        require(originalId.length <= MAX_SELECTOR_LENGTH) { "章节元素标识过长，无法安全分块" }
        val selector = when {
            originalId.isNotBlank() -> "#" + EpubChunkSelectors.escape(originalId)
            parentIndex == null -> "body"
            else -> nodes[parentIndex].selector + ">" + EpubChunkSelectors.escape(name) + ":nth-of-type(" + nth + ")"
        }
        selectorCharacters += selector.length
        require(selector.length <= MAX_SELECTOR_LENGTH) { "章节嵌套过深，无法安全分块" }
        require(selectorCharacters <= MAX_SELECTOR_CHARACTERS) { "章节定位信息过大，无法安全分块" }
        val ordinal = nodes.size
        val id = originalId.ifBlank { prefix + ordinal }
        nodes += EpubChunkNode(selector, id, ordinal - 1, originalId.isBlank())
        registered[element] = ordinal
        element.attr(NODE_ATTRIBUTE, ordinal.toString())
        if (originalId.isBlank()) element.attr("id", id)
        return ordinal
    }

    private fun append(node: Node, ancestors: List<Element>) {
        ancestors.forEach(::register)
        val size = node.outerHtml().length
        require(size <= MAX_ATOMIC_CHARACTERS) { "单个表格或段落过大，暂时无法安全分块" }
        if (weight > 0 && weight + size > targetCharacters) flush()
        val output = writer ?: PartWriter(html, head, parts.size > 0).also { writer = it }
        output.append(node, ancestors)
        val ordinal = (node as? Element)?.let(registered::get)
            ?: ancestors.lastOrNull()?.let(::register) ?: 0
        first = minOf(first, ordinal)
        last = maxOf(last, nodes[ordinal].end.coerceAtLeast(ordinal))
        ancestors.forEach { ancestor ->
            val at = register(ancestor)
            nodes[at].end = maxOf(nodes[at].end, last)
        }
        weight += size
    }

    private fun flush() {
        val output = writer ?: return
        check()
        require(parts.size < MAX_PARTS) { "章节分块数量过多" }
        val fileName = filePrefix + "-" + parts.size + ".xhtml"
        val bytes = output.finish().toByteArray(Charsets.UTF_8)
        totalWritten += bytes.size
        require(totalWritten <= minOf(MAX_WRITTEN_BYTES, maxWrittenBytes)) { "章节分块缓存过大" }
        File(directory, fileName).writeBytes(bytes)
        parts += EpubChunkPart(fileName, first, last, weight.coerceAtLeast(1))
        writer = null
        weight = 0
        first = Int.MAX_VALUE
        last = 0
    }

    private class PartWriter(html: Element?, head: Element?, continuation: Boolean) {
        private val document = Document("").apply {
            outputSettings().prettyPrint(false).syntax(Document.OutputSettings.Syntax.xml).charset(Charsets.UTF_8)
        }
        private val root = (html?.shallowClone() ?: Element("html")).also(document::appendChild)
        private val clones = mutableMapOf<String, Element>()
        init {
            val copy = head?.clone() ?: Element("head")
            copy.select("meta[charset],meta[http-equiv=content-type]").remove()
            copy.appendElement("meta").attr("charset", "utf-8")
            root.appendChild(copy)
            if (continuation) root.attr("data-shenread-continuation", "true")
        }
        fun append(node: Node, ancestors: List<Element>) {
            var parent = root
            for (ancestor in ancestors) {
                val key = ancestor.attr(NODE_ATTRIBUTE)
                parent = clones.getOrPut(key) { ancestor.shallowClone().also(parent::appendChild) }
            }
            parent.appendChild(node.clone())
        }
        fun finish(): String = document.outerHtml()
    }

    private companion object {
        const val NODE_ATTRIBUTE = "data-shenread-original-node"
        const val TARGET_CHARACTERS = 8 * 1024
        const val MAX_ATOMIC_CHARACTERS = 2 * 1024 * 1024
        const val MAX_NODES = 200_000
        const val MAX_SELECTOR_LENGTH = 4096
        const val MAX_SELECTOR_CHARACTERS = 8 * 1024 * 1024
        const val MAX_PARTS = 2048
        const val MAX_WRITTEN_BYTES = 32L * 1024 * 1024
        val CONTAINERS = setOf("body", "div", "section", "article", "main", "blockquote", "header", "footer")
    }
}
