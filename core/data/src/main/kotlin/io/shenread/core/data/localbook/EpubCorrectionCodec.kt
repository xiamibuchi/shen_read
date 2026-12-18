package io.shenread.core.data.localbook

import io.shenread.core.model.book.CorrectionChange
import io.shenread.core.model.book.CorrectionDiff
import io.shenread.core.model.book.CorrectionPart
import io.shenread.core.model.book.EpubLocation
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.nodes.XmlDeclaration
import org.jsoup.parser.Parser
import java.io.File
import java.net.URI
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Text-node surgery keeps markup, inline formatting, media and link targets in place. */
internal class EpubCorrectionCodec(private val source: File, href: String) {
    val resource: String = URI(href).path.removePrefix("/")
    private val document: Document
    private val nodes: List<TextNode>
    init {
        require(resource.split('/').none { it == ".." } && '\\' !in resource) { "章节资源路径无效" }
        val bytes = ZipFile(source).use { zip ->
            val entry = requireNotNull(zip.getEntry(resource)) { "EPUB 章节不存在" }
            require(entry.size in 0..RESOURCE_LIMIT) { "章节过大，请拆分后再编辑" }
            zip.getInputStream(entry).use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(COPY_BUFFER)
                while (output.size() <= RESOURCE_LIMIT) {
                    val count = input.read(buffer, 0, minOf(buffer.size, RESOURCE_LIMIT + 1 - output.size()))
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        }
        require(bytes.size <= RESOURCE_LIMIT) { "章节过大" }
        document = Jsoup.parse(bytes.inputStream(), null, "", Parser.xmlParser())
        document.outputSettings().prettyPrint(false).charset(Charsets.UTF_8)
        document.childNodes().filterIsInstance<XmlDeclaration>().filter { it.name() == "xml" }
            .forEach { it.attr("encoding", "UTF-8") }
        require(document.selectFirst("body") != null) { "仅支持包含 XHTML 正文的 EPUB 章节" }
        nodes = textNodes(requireNotNull(document.selectFirst("body")))
    }

    fun parts(selection: EpubLocation?): List<CorrectionPart> {
        if (selection != null) {
            val text = nodes.joinToString("") { it.wholeText }
            val quote = requireNotNull(selection.highlight).takeIf { it.isNotEmpty() }
                ?: error("请先选择需要修改的文字")
            val hits = mutableListOf<Int>()
            var index = text.indexOf(quote)
            while (index >= 0) {
                val before = selection.before.orEmpty()
                val after = selection.after.orEmpty()
                if (text.substring(0, index).endsWith(before) &&
                    text.substring(index + quote.length).startsWith(after)
                ) {
                    hits += index
                }
                index = text.indexOf(quote, index + 1)
            }
            require(hits.size == 1) { "选文无法唯一对应原文，请使用编辑本章定位修改" }
            return listOf(CorrectionPart("range:" + hits.single() + ":" + (hits.single() + quote.length), quote))
        }
        val groups = nodes.withIndex().groupBy { (_, node) ->
            generateSequence(node.parent()) { it.parent() }
                .filterIsInstance<Element>().firstOrNull { it.normalName() in BLOCK_TAGS } ?: node.parent()
        }
        return groups.values.mapNotNull { group ->
            val text = group.joinToString("") { it.value.wholeText }
            if (text.isBlank()) null else CorrectionPart(group.joinToString(",") { it.index.toString() }, text)
        }.also { require(it.isNotEmpty()) { "本章没有可编辑文字" } }
    }

    fun rewrite(parts: List<CorrectionPart>, values: List<String>, destination: File, check: () -> Unit = {}) {
        require(parts.size == values.size && values.sumOf { it.length } <= RESOURCE_LIMIT) { "编辑内容过长" }
        val changes = parts.zip(values).filter { (part, value) -> part.text != value }.flatMap { (part, value) ->
            if (part.key.startsWith("range:")) {
                val (start, end) = part.key.removePrefix("range:").split(':').map(String::toLong)
                require(nodes.joinToString("") { it.wholeText }.substring(start.toInt(), end.toInt()) == part.text)
                listOf(CorrectionChange.between(part.text, value, start))
            } else {
                val indices = part.key.split(',').map(String::toInt)
                require(indices == (indices.first()..indices.last()).toList()) { "此段包含交错结构，请使用选文修改" }
                require(indices.joinToString("") { nodes[it].wholeText } == part.text) { "编辑快照已失效" }
                val start = nodes.take(indices.first()).sumOf { it.wholeText.length }.toLong()
                if (indices.size == 1) {
                    listOf(CorrectionChange.between(part.text, value, start))
                } else {
                    CorrectionDiff.changes(part.text, value, start)
                }
            }
        }
        changes.sortedByDescending { it.start }.forEach(::replace)
        val edited = document.outerHtml().toByteArray(Charsets.UTF_8)
        require(edited.size <= RESOURCE_LIMIT) { "章节过大" }
        ZipFile(source).use { zip ->
            ZipOutputStream(destination.outputStream().buffered()).use { output ->
                val mime = "application/epub+zip".toByteArray(Charsets.US_ASCII)
                output.putNextEntry(
                    ZipEntry("mimetype").apply {
                        method = ZipEntry.STORED
                        size = mime.size.toLong()
                        crc = CRC32().apply { update(mime) }.value
                    },
                )
                output.write(mime)
                output.closeEntry()
                zip.entries().asSequence().filter { it.name != "mimetype" }.forEach { entry ->
                    check()
                    output.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                    if (entry.name == resource) {
                        output.write(edited)
                    } else {
                        copyResource(zip, entry, output, check)
                    }
                    output.closeEntry()
                }
            }
        }
    }

    private fun copyResource(zip: ZipFile, entry: ZipEntry, output: ZipOutputStream, check: () -> Unit) {
        zip.getInputStream(entry).use { input ->
            val buffer = ByteArray(COPY_BUFFER)
            while (true) {
                check()
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        }
    }

    private fun replace(change: CorrectionChange) {
        var offset = 0L
        var inserted = false
        for (node in nodes) {
            val text = node.wholeText
            val end = offset + text.length
            if ((change.start < end && change.end >= offset) || (change.start == end && node === nodes.last())) {
                val startInNode = (change.start - offset).coerceIn(0, text.length.toLong()).toInt()
                val endInNode = (change.end - offset).coerceIn(0, text.length.toLong()).toInt()
                val replacement = if (!inserted) change.text.also { inserted = true } else ""
                node.text(text.take(startInNode) + replacement + text.substring(endInNode))
            }
            offset = end
        }
        require(inserted) { "修改位置不存在" }
    }

    private fun textNodes(element: Element): List<TextNode> = buildList {
        for (child in element.childNodes()) {
            when (child) {
                is TextNode -> add(child)
                is Element -> if (child.normalName() !in EXCLUDED_TAGS) addAll(textNodes(child))
            }
        }
    }

    private companion object {
        const val RESOURCE_LIMIT = 2 * 1024 * 1024
        const val COPY_BUFFER = 64 * 1024
        val BLOCK_TAGS = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "td", "th", "div", "pre", "body")
        val EXCLUDED_TAGS = setOf("script", "style", "svg", "math")
    }
}
