package io.shenread.core.data.repository

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Closed flat namespace, bounded expanded bytes and checked assets before any restore mutation. */
internal object ReadingArchiveFiles {
    const val METADATA_LIMIT = 8L * 1024 * 1024
    const val ASSET_LIMIT = 512L * 1024 * 1024
    const val TOTAL_LIMIT = 1024L * 1024 * 1024
    const val ARCHIVE_LIMIT = TOTAL_LIMIT + 2 * METADATA_LIMIT
    private const val ENTRY_LIMIT = 20_000
    fun hash(file: File, check: () -> Unit = {}): String = file.inputStream().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var count = input.read(buffer)
        while (count >= 0) {
            check()
            digest.update(buffer, 0, count)
            count = input.read(buffer)
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
    fun copy(input: InputStream, output: OutputStream, limit: Long, check: () -> Unit): Long {
        val buffer = ByteArray(65536)
        var total = 0L
        var count = input.read(buffer)
        while (count >= 0) {
            check()
            total += count
            require(total <= limit) { "备份资产超过大小限制" }
            output.write(buffer, 0, count)
            count = input.read(buffer)
        }
        return total
    }
    fun write(target: File, metadata: String, assets: Map<String, File>, check: () -> Unit) {
        require(metadata.toByteArray().size <= METADATA_LIMIT) { "备份标注或目录过多" }
        require(
            assets.size <= ENTRY_LIMIT && assets.values.all { it.length() in 0..ASSET_LIMIT } &&
                assets.values.sumOf { it.length() } <= TOTAL_LIMIT,
        ) { "备份超过单文件 512 MiB 或总计 1 GiB 限制" }
        ZipOutputStream(target.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("reading-backup.json"))
            zip.write(metadata.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            var total = 0L
            for ((name, file) in assets) {
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().use { total += copy(it, zip, ASSET_LIMIT, check) }
                require(total <= TOTAL_LIMIT) { "备份超过总大小限制" }
                zip.closeEntry()
            }
        }
    }
    fun metadata(archive: File): String = ZipFile(archive).use { zip ->
        require(zip.size() <= ENTRY_LIMIT + 1) { "备份条目过多" }
        val entry = requireNotNull(zip.getEntry("reading-backup.json")) { "不是单书阅读备份" }
        val output = java.io.ByteArrayOutputStream()
        zip.getInputStream(entry).use { copy(it, output, METADATA_LIMIT) {} }
        output.toString(Charsets.UTF_8.name())
    }
    fun extract(archive: File, directory: File, hashes: Map<String, String>, check: () -> Unit) {
        require(hashes.size <= ENTRY_LIMIT) { "备份条目过多" }
        require(hashes.keys.all { it.matches(Regex("[a-z0-9_-]+[.][a-z0-9]+")) }) { "备份包含非法资产路径" }
        require(hashes.values.all { it.matches(Regex("[0-9a-f]{64}")) }) { "备份资产摘要无效" }
        ZipFile(archive).use { zip ->
            require(zip.size() <= ENTRY_LIMIT + 1) { "备份条目过多" }
            val names = zip.entries().asSequence().map { it.name }.toList()
            require(names.size == names.distinct().size && names.toSet() == hashes.keys + "reading-backup.json") {
                "备份含重复、缺失或未知条目"
            }
            val expanded = hashes.keys.sumOf { name ->
                val size = zip.getEntry(name).size
                require(size in 0..ASSET_LIMIT) { "备份资产大小无效或超过 512 MiB" }
                size
            }
            require(expanded <= TOTAL_LIMIT) { "备份超过 1 GiB 总大小限制" }
            require(directory.usableSpace >= expanded + METADATA_LIMIT) { "存储空间不足，无法解开阅读备份" }
            var total = 0L
            for ((name, expectedHash) in hashes) {
                val file = File(directory, name)
                zip.getInputStream(zip.getEntry(name)).use { input ->
                    file.outputStream().use { total += copy(input, it, ASSET_LIMIT, check) }
                }
                require(total <= TOTAL_LIMIT && hash(file, check) == expectedHash) { "备份资产校验失败" }
            }
        }
    }
}
