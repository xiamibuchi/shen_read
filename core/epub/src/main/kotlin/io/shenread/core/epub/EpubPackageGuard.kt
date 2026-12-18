package io.shenread.core.epub

import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/** Container limits only. OPF, navigation, XHTML and CSS belong to the mature EPUB engine. */
object EpubPackageGuard {
    private const val MAX_ENTRIES = 20_000
    private const val MAX_RESOURCE = 64L * 1024 * 1024
    private const val MAX_EXPANDED = 2L * 1024 * 1024 * 1024
    private const val MAX_RATIO = 1_000
    private const val MIMETYPE_BYTES = 64
    private const val CONTROL_CODE_LIMIT = 32

    fun isEpub(file: File): Boolean = ZipFile(file).use { zip ->
        zip.getEntry("META-INF/container.xml") != null ||
            zip.getEntry("mimetype")?.let { entry ->
                zip.getInputStream(entry).use(::mimeTypePrefix) ==
                    "application/epub+zip"
            } == true
    }

    fun validate(file: File, checkCancellation: () -> Unit = {}) {
        ZipFile(file).use { zip ->
            require(zip.size() <= MAX_ENTRIES) { "EPUB 内文件过多" }
            val names = HashSet<String>()
            var expanded = 0L
            zip.entries().asSequence().forEach { entry ->
                checkCancellation()
                val name = entry.name
                require(
                    !name.startsWith('/') && '\\' !in name && ':' !in name &&
                        name.split('/').none { it == ".." } && name.none { it.code < CONTROL_CODE_LIMIT } &&
                        names.add(name),
                ) { "EPUB 包含不安全或重复的文件路径" }
                require(entry.size in 0..MAX_RESOURCE) { "EPUB 单个资源超过 64 MiB 或长度无效" }
                expanded += entry.size
                require(expanded <= MAX_EXPANDED) { "EPUB 展开后超过 2 GiB" }
                require(entry.size <= (entry.compressedSize.coerceAtLeast(1) * MAX_RATIO)) { "EPUB 压缩比例异常" }
            }
            require(zip.getEntry("META-INF/container.xml") != null) { "EPUB 缺少容器目录" }
        }
    }

    // Keep the bounded sniff available on API 31 without InputStream.readNBytes (API 33).
    private fun mimeTypePrefix(input: InputStream): String {
        val prefix = ByteArray(MIMETYPE_BYTES)
        var size = 0
        while (size < prefix.size) {
            val count = input.read(prefix, size, prefix.size - size)
            if (count <= 0) break
            size += count
        }
        return String(prefix, 0, size, Charsets.US_ASCII).trim()
    }
}
