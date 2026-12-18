package io.shenread.core.archive

import java.io.File
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipFile

/** ZIP stays behind the same entry/path/size checks as the native RAR/7z adapter. */
internal class ZipArchiveEngine(private val limits: ArchiveLimits) : ArchiveEngine {
    override fun inspect(file: File, check: () -> Unit): List<ArchiveItem> = ZipFile(file).use { zip ->
        val names = HashSet<String>()
        var total = 0L
        zip.entries().asSequence().map { entry ->
            check()
            val name = entry.name
            require(
                name.isNotBlank() && !name.startsWith('/') && ':' !in name && '\\' !in name &&
                    '\u0000' !in name && name.split('/').none { it == ".." },
            ) { "压缩包包含无效路径" }
            require(names.add(name) && names.size <= limits.entries) { "压缩包条目重复或过多" }
            require(entry.size in 0..limits.entryBytes) { "压缩包条目过大或大小未知" }
            require(entry.size <= limits.totalBytes - total) { "压缩包展开大小超过限制" }
            total += entry.size
            ArchiveItem(name, entry.size, entry.isDirectory)
        }.toList()
    }

    override fun extract(file: File, item: ArchiveItem, output: OutputStream, check: () -> Unit) {
        openExtraction(file).use { it.extract(item, output, check) }
    }

    override fun openExtraction(file: File): ArchiveExtraction = object : ArchiveExtraction {
        private val zip = ZipFile(file)
        override fun extract(item: ArchiveItem, output: OutputStream, check: () -> Unit) {
            val entry = requireNotNull(zip.getEntry(item.name)) { "压缩包中没有该文件" }
            require(!entry.isDirectory && entry.size == item.size) { "压缩包条目无效" }
            val crc = CRC32()
            var size = 0L
            zip.getInputStream(entry).use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    check()
                    val count = input.read(buffer)
                    if (count < 0) break
                    size += count
                    require(size <= item.size && size <= limits.entryBytes) { "压缩包实际展开大小超过限制" }
                    crc.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                }
            }
            require(size == item.size && crc.value == entry.crc) { "ZIP 内容不完整或 CRC 校验失败" }
        }
        override fun close() = zip.close()
    }
}
