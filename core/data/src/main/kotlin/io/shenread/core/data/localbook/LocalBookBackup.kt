package io.shenread.core.data.localbook

import com.google.gson.Gson
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookmarkEntity
import io.shenread.core.database.entity.HighlightEntity
import io.shenread.core.database.entity.LocalDocumentEntity
import io.shenread.core.database.entity.ReadingPositionEntity
import io.shenread.core.model.book.TextBlockIndex
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A local-book backup is a closed set of entries; archive paths are never used as filesystem paths. */
internal object LocalBookBackup {
    data class Snapshot(
        val format: Int = 1,
        val book: BookEntity,
        val document: LocalDocumentEntity,
        val bookmarks: List<BookmarkEntity>,
        val highlights: List<HighlightEntity>,
        val position: ReadingPositionEntity?,
    )
    private const val METADATA_LIMIT = 2 * 1024 * 1024
    private const val ASSET_LIMIT = 512L * 1024 * 1024
    private const val COPY_BUFFER = 65536
    private const val METADATA_BUFFER = 4096
    private const val ZIP_P = 80
    private const val ZIP_K = 75
    private val gson = Gson()
    fun isZip(file: File): Boolean = file.inputStream().use { it.read() == ZIP_P && it.read() == ZIP_K }

    fun write(snapshot: Snapshot, dir: File, manifest: TxtManifest, output: OutputStream, check: () -> Unit) {
        ZipOutputStream(output.buffered()).use { zip ->
            fun entry(name: String, content: ByteArray) {
                require(content.size <= METADATA_LIMIT) { "备份元数据超过 2 MiB，请减少标注或目录数量" }
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
            val portable = snapshot.copy(
                book = snapshot.book.copy(coverUrl = null, customCoverUrl = null),
                document = snapshot.document.copy(sourceUri = null),
            )
            entry("backup.json", gson.toJson(portable).toByteArray())
            entry("manifest.json", gson.toJson(manifest).toByteArray())
            for (name in listOf("content.utf8", "original.bin")) {
                val file = if (name == "original.bin" && manifest.originalAvailable) {
                    File(dir, "original-${snapshot.document.rawHash}.bin").takeIf { it.isFile } ?: File(dir, name)
                } else {
                    File(dir, name)
                }
                if (!file.exists()) continue
                if (name == "original.bin") {
                    require(TxtFileCodec.hash(file) == snapshot.document.rawHash) { "原件校验失败，请重新选择原文件后备份" }
                }
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().use { input -> copy(input, zip, check) }
                zip.closeEntry()
            }
        }
    }

    fun extract(archive: File, destination: File, check: () -> Unit): Snapshot = ZipFile(archive).use { zip ->
        val metadata = zip.getEntry("backup.json") ?: error("这不是本应用的 TXT 备份，请选择 TXT 或本地书备份")
        val snapshot = zip.getInputStream(metadata).use { input ->
            gson.fromJson(String(limitedBytes(input, METADATA_LIMIT), Charsets.UTF_8), Snapshot::class.java)
        }
        require(snapshot.format == 1) { "不支持此备份版本" }
        require(snapshot.book.origin.startsWith("loc_book")) { "备份不是本地文本书籍" }
        extractAssets(zip, destination, check)
        val manifest = File(destination, "manifest.json").reader().use { gson.fromJson(it, TxtManifest::class.java) }
        require(manifest.revision == snapshot.document.revision) { "备份版本与正文不符" }
        require(TxtFileCodec.hash(File(destination, "content.utf8")) == manifest.revision) { "备份正文校验失败" }
        if (manifest.originalAvailable) {
            require(TxtFileCodec.hash(File(destination, "original.bin")) == snapshot.document.rawHash) { "备份原件校验失败" }
        }
        validateIndex(destination, manifest, check)
        snapshot
    }

    private fun extractAssets(zip: ZipFile, destination: File, check: () -> Unit) {
        for (name in listOf("content.utf8", "original.bin", "manifest.json")) {
            val entry = zip.getEntry(name)
            if (entry == null && name == "original.bin") continue
            requireNotNull(entry) { "备份缺少 $name" }
            zip.getInputStream(entry).use { input ->
                File(destination, name).outputStream().use { output ->
                    if (name ==
                        "manifest.json"
                    ) {
                        output.write(limitedBytes(input, METADATA_LIMIT))
                    } else {
                        copy(input, output, check)
                    }
                }
            }
        }
    }

    private fun validateIndex(destination: File, manifest: TxtManifest, check: () -> Unit) {
        require(manifest.format == 1) { "不支持此索引版本" }
        require(manifest.bytes == File(destination, "content.utf8").length()) { "备份文件长度不符" }
        require(manifest.blocks.isNotEmpty() && manifest.chapters.isNotEmpty()) { "备份索引为空" }
        require(manifest.blocks.first().byteStart == 0L && manifest.blocks.first().start == 0L) { "备份索引起点无效" }
        // Reconstruct all byte/UTF-16 boundaries instead of trusting imported offsets.
        val verified = TxtFileCodec.indexLegacy(
            File(destination, "content.utf8"),
            manifest.chapters.map {
                it.title to
                    it.byteStart
            },
            check,
        )
        require(verified.length == manifest.length && verified.bytes == manifest.bytes) { "备份索引长度无效" }
        val verifiedBlocks = TxtFileCodec.indexLegacy(
            File(destination, "content.utf8"),
            manifest.blocks.map { "" to it.byteStart },
            check,
        ).chapters.map { TextBlockIndex(it.byteStart, it.byteEnd, it.start, it.end) }
        require(verified.chapters == manifest.chapters && verifiedBlocks == manifest.blocks) {
            "备份的字符与字节索引不匹配"
        }
    }

    private fun copy(input: InputStream, output: OutputStream, check: () -> Unit) {
        val buffer = ByteArray(COPY_BUFFER)
        var size = 0L
        while (true) {
            check()
            val count = input.read(buffer)
            if (count < 0) return
            size += count
            require(size <= ASSET_LIMIT) { "单个备份文件超过 512 MiB，请分开备份" }
            output.write(buffer, 0, count)
        }
    }
    private fun limitedBytes(input: InputStream, limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(METADATA_BUFFER)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return output.toByteArray()
            require(output.size() + count <= limit) { "备份元数据过大" }
            output.write(buffer, 0, count)
        }
    }
}
