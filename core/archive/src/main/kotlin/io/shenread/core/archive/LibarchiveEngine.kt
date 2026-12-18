package io.shenread.core.archive

import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveException
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.CRC32

/** Native APIs and their lifetimes are confined to this provider. Call on an IO dispatcher. */
internal class LibarchiveEngine(private val limits: ArchiveLimits) : ArchiveEngine {
    override fun inspect(file: File, check: () -> Unit): List<ArchiveItem> = withArchive(file, check) { reader ->
        val result = ArrayList<ArchiveItem>()
        while (true) result += reader.next() ?: break
        result
    }

    override fun extract(file: File, item: ArchiveItem, output: OutputStream, check: () -> Unit) {
        openExtraction(file).use { it.extract(item, output, check) }
    }

    override fun openExtraction(file: File): ArchiveExtraction = SolidExtraction(file, limits)

    private fun <T> withArchive(file: File, check: () -> Unit, action: (NativeArchiveReader) -> T): T {
        check()
        StandaloneArchiveGuard.validate(file)
        return try {
            NativeArchiveReader(file, limits, check).use(action)
        } catch (error: ArchiveException) {
            check()
            if (error.message.orEmpty().contains("solid archive support unavailable")) {
                throw IOException("暂不支持旧版 RAR4 solid 压缩，请转为 RAR5、7z 或 ZIP 后导入", error)
            }
            throw IOException("压缩包无法读取：可能已损坏、需要密码、属于分卷，或使用了不支持的压缩方式", error)
        }
    }
}

/** One seekable native reader per operation. Callbacks check cancellation during compressed input reads. */
internal class NativeArchiveReader(file: File, private val limits: ArchiveLimits, private val check: () -> Unit) :
    java.io.Closeable {
    private val rar4 = Rar4Checksums.read(file, limits.entries, check)?.iterator()
    private var checksum: Rar4Checksum? = null
    private val input = RandomAccessFile(file, "r")
    private var archive = 0L
    private var started = System.nanoTime()
    private var count = 0
    private var total = 0L
    private val names = HashSet<String>()

    @Suppress("TooGenericExceptionCaught") // Release the native handle and file on every constructor failure.
    private fun open() {
        try {
            archive = Archive.readNew()
            configure()
            Archive.readOpen1(archive)
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    init {
        open()
    }

    private fun configure() {
        Archive.setCharset(archive, Charsets.UTF_8.name().toByteArray())
        Archive.readSupportFilterNone(archive)
        Archive.readSupportFormatRar(archive)
        Archive.readSupportFormatRar5(archive)
        Archive.readSupportFormat7zip(archive)
        Archive.readSetCallbackData(archive, input)
        val buffer = ByteBuffer.allocateDirect(BUFFER_BYTES)
        Archive.readSetReadCallback<RandomAccessFile>(archive) { _, source ->
            checkpoint()
            buffer.clear()
            source.channel.read(buffer)
            buffer.flip()
            buffer
        }
        Archive.readSetSeekCallback<RandomAccessFile>(archive) { _, source, offset, whence ->
            checkpoint()
            val base = when (whence) {
                SEEK_SET -> 0L
                SEEK_CUR -> source.filePointer
                SEEK_END -> source.length()
                else -> error("压缩包偏移无效")
            }
            require(offset >= -base && offset <= source.length() - base) { "压缩包偏移越界" }
            source.seek(base + offset)
            source.filePointer
        }
    }

    fun next(): ArchiveItem? {
        checkpoint()
        val entry = Archive.readNextHeader(archive)
        if (entry == 0L) return null
        require(++count <= limits.entries) { "压缩包条目过多" }
        require(!ArchiveEntry.isEncrypted(entry)) { "暂不支持加密压缩包，请先解密后导入" }
        require(!ArchiveEntry.hardlinkIsSet(entry) && ArchiveEntry.symlink(entry) == null) { "压缩包包含链接条目" }
        val type = ArchiveEntry.filetype(entry)
        require(type == ArchiveEntry.AE_IFREG || type == ArchiveEntry.AE_IFDIR) { "压缩包包含特殊文件" }
        val name = requireNotNull(ArchiveEntry.pathnameUtf8(entry)) { "压缩包文件名编码无法识别" }
        require(name.length <= NAME_LENGTH && safeName(name)) { "压缩包包含无效路径" }
        require(names.add(name)) { "压缩包包含重复条目：$name" }
        val size = ArchiveEntry.size(entry)
        require(ArchiveEntry.sizeIsSet(entry) && size in 0..limits.entryBytes) { "压缩包条目大小无效或过大" }
        checksum = rar4?.let {
            require(it.hasNext()) { "RAR 校验索引缺失" }
            it.next().also { value -> require(value.size == size) { "RAR 校验索引不符" } }
        }
        total += size
        require(total <= limits.totalBytes) { "压缩包展开大小超过限制" }
        return ArchiveItem(name, size, type == ArchiveEntry.AE_IFDIR)
    }

    fun hasPassed(name: String): Boolean = name in names
    fun beginOperation() {
        started = System.nanoTime()
    }

    fun copy(item: ArchiveItem, output: OutputStream) {
        val buffer = ByteBuffer.allocateDirect(BUFFER_BYTES)
        val bytes = ByteArray(BUFFER_BYTES)
        var size = 0L
        val crc = CRC32()
        while (true) {
            checkpoint()
            buffer.clear()
            Archive.readData(archive, buffer)
            buffer.flip()
            val length = buffer.remaining()
            if (length == 0) break
            size += length
            require(size <= item.size && size <= limits.entryBytes) { "页面实际解压大小超过限制" }
            buffer.get(bytes, 0, length)
            crc.update(bytes, 0, length)
            output.write(bytes, 0, length)
        }
        require(size == item.size) { "页面内容不完整：${item.name}" }
        checksum?.let { if (crc.value != it.crc) throw IOException("RAR 页面 CRC 校验失败：${item.name}") }
    }

    private fun checkpoint() {
        check()
        require(System.nanoTime() - started <= TIMEOUT_NANOS) { "压缩包处理超时，请拆分后导入" }
    }

    override fun close() {
        try {
            if (archive != 0L) Archive.free(archive)
        } finally {
            archive = 0L
            input.close()
        }
    }

    private fun safeName(name: String) = name.isNotEmpty() && !name.startsWith('/') &&
        WINDOWS_SEPARATOR !in name && ':' !in name && 0.toChar() !in name && name.split('/').none { it == ".." }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        val WINDOWS_SEPARATOR = 92.toChar()
        const val NAME_LENGTH = 1024
        const val TIMEOUT_NANOS = 90_000_000_000L
        const val SEEK_SET = 0
        const val SEEK_CUR = 1
        const val SEEK_END = 2
    }
}
