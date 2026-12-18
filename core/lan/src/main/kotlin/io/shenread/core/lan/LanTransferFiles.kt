package io.shenread.core.lan

import com.google.gson.Gson
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** No archive is extracted here. All paths come from generated task IDs and fixed child names. */
internal class LanTransferFiles(private val root: File) {
    private val gson = Gson()

    fun create(id: String) {
        require(validId(id)) { "传输任务标识无效" }
        check(root.isDirectory || root.mkdirs()) { "无法创建传输目录" }
        val directory = directory(id)
        check(directory.isDirectory || directory.mkdir()) { "无法创建任务目录" }
    }

    fun load(): List<LanTransferRecord> = root.listFiles().orEmpty().filter { validId(it.name) }
        .mapNotNull { candidate -> readRecord(candidate.name) }

    // Corrupt private metadata is quarantined in place; never guess an owner or delete book data.
    @Suppress("TooGenericExceptionCaught")
    private fun readRecord(id: String): LanTransferRecord? = try {
        val file = child(id, "task.json")
        if (!file.isFile) {
            null
        } else {
            require(file.length() <= MAX_METADATA_BYTES)
            val record = requireNotNull(gson.fromJson(file.readText(), LanTransferRecord::class.java))
            require(record.id == id && record.peerId.isNotBlank() && record.peerId.length <= MAX_PEER_LENGTH)
            record
        }
    } catch (_: Exception) {
        null
    }

    fun save(record: LanTransferRecord) {
        val bytes = gson.toJson(record).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_METADATA_BYTES) { "传输清单过大" }
        write(child(record.id, "task.json"), bytes)
    }

    fun writeChunk(id: String, index: Int, bytes: ByteArray) = write(child(id, "chunk-$index"), bytes)

    fun chunk(id: String, index: Int): File = child(id, "chunk-$index")
    fun exportPart(id: String): File = child(id, "export.part")
    fun assembledPart(id: String): File = child(id, "assembled.part")
    fun payload(manifest: LanTransferManifest): File = child(
        manifest.id,
        if (manifest.kind == io.shenread.core.contracts.repository.LanTransferKind.ORIGINAL) {
            manifest.fileName
        } else {
            "payload.${extension(manifest)}"
        },
    )

    fun publish(part: File, destination: File) {
        require(part.canonicalFile.parentFile == destination.canonicalFile.parentFile)
        Files.move(
            part.toPath(),
            destination.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }

    fun write(destination: File, bytes: ByteArray) {
        val part = child(destination.parentFile.name, destination.name + ".tmp")
        try {
            FileOutputStream(part).use {
                it.write(bytes)
                it.fd.sync()
            }
            publish(part, destination)
        } finally {
            part.delete()
        }
    }

    fun readChunk(id: String, index: Int, length: Int): ByteArray {
        val file = chunk(id, index)
        require(file.isFile && file.length() == length.toLong()) { "传输分块已丢失，请重新发送" }
        return DataInputStream(file.inputStream()).use { input ->
            ByteArray(length).also {
                input.readFully(it)
                require(input.read() == -1) { "分块长度变化" }
            }
        }
    }

    /** Files.walk does not follow symbolic links; cleanup cannot traverse an external book directory. */
    fun delete(id: String) {
        val directory = directory(id)
        if (!directory.exists()) return
        Files.walk(directory.toPath()).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::delete)
        }
    }

    fun deleteContent(id: String) {
        val directory = directory(id)
        if (!directory.exists()) return
        Files.walk(directory.toPath()).use { paths ->
            paths.filter { it != directory.toPath() && it.fileName.toString() != "task.json" }
                .sorted(Comparator.reverseOrder()).forEach(Files::delete)
        }
    }

    fun diskBytes(id: String? = null): Long {
        val directory = if (id == null) root else directory(id)
        if (!directory.exists()) return 0
        return Files.walk(directory.toPath()).use { paths ->
            paths.filter { Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) }
                .mapToLong(Files::size).sum()
        }
    }

    fun usableSpace(): Long = if (root.exists()) root.usableSpace else root.parentFile.usableSpace

    private fun directory(id: String): File {
        require(validId(id)) { "传输任务标识无效" }
        val directory = File(root, id)
        require(!Files.isSymbolicLink(directory.toPath()) && directory.canonicalFile.parentFile == root.canonicalFile) {
            "传输目录无效"
        }
        return directory
    }
    private fun child(id: String, name: String): File {
        require(name.isNotBlank() && '/' !in name && '\\' !in name && name != "." && name != "..")
        val directory = directory(id)
        val file = File(directory, name)
        require(!Files.isSymbolicLink(file.toPath()) && file.canonicalFile.parentFile == directory.canonicalFile) {
            "传输文件路径无效"
        }
        return file
    }

    companion object {
        private const val MAX_METADATA_BYTES = 1024 * 1024
        private const val MAX_PEER_LENGTH = 200
        fun validId(id: String): Boolean = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
        fun hash(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
        fun extension(manifest: LanTransferManifest): String = when (manifest.kind) {
            io.shenread.core.contracts.repository.LanTransferKind.SOURCES -> "lgsb"

            io.shenread.core.contracts.repository.LanTransferKind.SHELF -> "zip"

            io.shenread.core.contracts.repository.LanTransferKind.BOOK,
            io.shenread.core.contracts.repository.LanTransferKind.READING_DATA,
            -> "lgrb"

            io.shenread.core.contracts.repository.LanTransferKind.ORIGINAL ->
                manifest.fileName.substringAfterLast('.', "bin").lowercase()
                    .takeIf { it.matches(Regex("[a-z0-9]{1,8}")) }
                    ?: "bin"
        }
        suspend fun digest(file: File, chunkBytes: Int): Pair<String, List<String>> {
            val digest = MessageDigest.getInstance("SHA-256")
            val chunks = mutableListOf<String>()
            file.inputStream().use { input ->
                val buffer = ByteArray(chunkBytes)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    var count = 0
                    while (count < buffer.size) {
                        val next = input.read(buffer, count, buffer.size - count)
                        if (next < 0) break
                        count += next
                    }
                    if (count == 0) break
                    digest.update(buffer, 0, count)
                    chunks += hash(if (count == buffer.size) buffer else buffer.copyOf(count))
                }
            }
            return hex(digest.digest()) to chunks
        }
    }
}
