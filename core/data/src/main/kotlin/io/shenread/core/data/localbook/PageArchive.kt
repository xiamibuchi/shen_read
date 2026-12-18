package io.shenread.core.data.localbook

import java.io.File
import java.io.OutputStream
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipFile

internal data class ArchivePage(val id: String, val size: Long, val crc: Long)

/** Only this adapter knows the archive implementation. No ZipEntry escapes this boundary. */
internal interface PageArchive : java.io.Closeable {
    fun inspect(file: File, check: () -> Unit): List<ArchivePage>
    fun extract(file: File, page: ArchivePage, output: OutputStream, check: () -> Unit)
    override fun close() {}
}

internal class ZipPageArchive(
    private val entryLimit: Int = 50_000,
    private val pageLimit: Int = 20_000,
    private val pageByteLimit: Long = DEFAULT_PAGE_BYTES,
    private val totalByteLimit: Long = DEFAULT_TOTAL_BYTES,
) : PageArchive {
    override fun inspect(file: File, check: () -> Unit): List<ArchivePage> = ZipFile(file).use { zip ->
        require(zip.size() <= entryLimit) { "压缩包条目过多（上限 $entryLimit）" }
        val names = HashSet<String>()
        val pages = ArrayList<ArchivePage>()
        var total = 0L
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            check()
            val entry = entries.nextElement()
            val name = entry.name
            require(name.length <= NAME_LIMIT && safeName(name)) { "压缩包包含无效路径" }
            require(names.add(name)) { "压缩包包含重复条目：$name" }
            val lower = name.lowercase(Locale.ROOT)
            require(lower != "mimetype" && lower != "meta-inf/container.xml" && !lower.endsWith(".opf")) {
                "这是 EPUB，EPUB 引擎尚未接入"
            }
            val hidden = name.split('/').any { it.startsWith('.') || it == "__MACOSX" }
            if (entry.isDirectory || hidden || lower.substringAfterLast('.') !in IMAGE_EXTENSIONS) continue
            require(entry.size in 1..pageByteLimit && entry.crc >= 0) { "图片条目无效或超过 128 MiB：$name" }
            total += entry.size
            require(total <= totalByteLimit) { "图片总大小超过限制" }
            require(pages.size < pageLimit) { "漫画页数过多（上限 $pageLimit）" }
            pages += ArchivePage(name, entry.size, entry.crc)
        }
        require(pages.isNotEmpty()) { "压缩包中没有可阅读的 JPG、PNG 或 WebP 图片" }
        pages.sortedWith { a, b -> NaturalPageOrder.compare(a.id, b.id) }
    }

    override fun extract(file: File, page: ArchivePage, output: OutputStream, check: () -> Unit) {
        ZipFile(file).use { zip ->
            val entry = requireNotNull(zip.getEntry(page.id)) { "原文件缺少页面：${page.id}" }
            require(entry.size == page.size && entry.crc == page.crc) { "页面索引与原文件不符" }
            val crc = CRC32()
            var size = 0L
            val buffer = ByteArray(64 * 1024)
            zip.getInputStream(entry).use { input ->
                while (true) {
                    check()
                    val count = input.read(buffer)
                    if (count < 0) break
                    size += count
                    require(size <= pageByteLimit && size <= page.size) { "页面解压大小超过限制" }
                    crc.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                }
            }
            require(size == page.size && crc.value == page.crc) { "页面已损坏：${page.id}" }
        }
    }

    private fun safeName(name: String): Boolean = name.isNotEmpty() && !name.startsWith('/') &&
        '\\' !in name && ':' !in name && '\u0000' !in name && name.split('/').none { it == ".." }

    private companion object {
        const val DEFAULT_PAGE_BYTES = 128L * 1024 * 1024
        const val DEFAULT_TOTAL_BYTES = 8L * 1024 * 1024 * 1024
        const val NAME_LIMIT = 1024
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
    }
}

/** Compare digit runs as integers without overflow; ties are deterministic, independent of locale. */
internal object NaturalPageOrder : Comparator<String> {
    private val runs = Regex("[0-9]+|[^0-9]+")
    override fun compare(a: String, b: String): Int {
        val left = runs.findAll(a).iterator()
        val right = runs.findAll(b).iterator()
        while (left.hasNext() && right.hasNext()) {
            val x = left.next().value
            val y = right.next().value
            val comparison = if (x[0] in '0'..'9' && y[0] in '0'..'9') {
                val nx = x.trimStart('0').ifEmpty { "0" }
                val ny = y.trimStart('0').ifEmpty { "0" }
                nx.length.compareTo(ny.length).takeIf { it != 0 } ?: nx.compareTo(ny)
            } else {
                x.compareTo(y, ignoreCase = true)
            }
            if (comparison != 0) return comparison
        }
        return left.hasNext().compareTo(right.hasNext()).takeIf { it != 0 } ?: a.compareTo(b)
    }
}
