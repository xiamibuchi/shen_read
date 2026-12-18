package io.shenread.core.archive

import java.io.File
import java.io.RandomAccessFile

internal data class Rar4Checksum(val size: Long, val crc: Long)

/** Header metadata only. Work around the backend's stored-RAR4 EOF path omitting its CRC check. */
internal object Rar4Checksums {
    fun read(file: File, limit: Int, check: () -> Unit): List<Rar4Checksum>? =
        RandomAccessFile(file, "r").use { input ->
            val signature = ByteArray(SIGNATURE_BYTES)
            input.readFully(signature)
            if (ArchiveFormat.detect(signature) != ArchiveFormat.RAR || signature.last() != 0.toByte()) return null
            val result = ArrayList<Rar4Checksum>()
            var offset = SIGNATURE_BYTES.toLong()
            var headers = 0
            while (offset < input.length()) {
                check()
                require(++headers <= limit * HEADER_MULTIPLIER) { "RAR 头数量过多" }
                input.seek(offset + TYPE_OFFSET)
                val type = input.readUnsignedByte()
                val flags = input.readUnsignedByte() or (input.readUnsignedByte() shl BITS_PER_BYTE)
                val headerSize = input.readUnsignedByte() or (input.readUnsignedByte() shl BITS_PER_BYTE)
                require(headerSize >= COMMON_SIZE && headerSize <= input.length() - offset) { "RAR 头被截断" }
                val packed = if (flags and LONG_BLOCK != 0) input.readUnsignedIntLe() else 0L
                var dataSize = packed
                if (type == FILE_TYPE) {
                    require(result.size < limit && headerSize >= FILE_HEADER_SIZE) { "RAR 文件头无效或过多" }
                    var size = input.readUnsignedIntLe()
                    input.readUnsignedByte() // Host OS.
                    val crc = input.readUnsignedIntLe()
                    if (flags and LARGE_FILE != 0) {
                        require(headerSize >= LARGE_HEADER_SIZE) { "RAR 大文件头被截断" }
                        input.seek(offset + HIGH_SIZE_OFFSET)
                        dataSize = dataSize or (input.readUnsignedIntLe() shl HIGH_SHIFT)
                        size = size or (input.readUnsignedIntLe() shl HIGH_SHIFT)
                    }
                    result += Rar4Checksum(size, crc)
                }
                val next = offset + headerSize
                require(dataSize >= 0 && dataSize <= input.length() - next) { "RAR 内容被截断" }
                offset = next + dataSize
                if (type == END_TYPE) break
            }
            result
        }
    private fun RandomAccessFile.readUnsignedIntLe() = Integer.reverseBytes(readInt()).toLong() and UINT_MASK
    private const val SIGNATURE_BYTES = 7
    private const val TYPE_OFFSET = 2
    private const val COMMON_SIZE = 7
    private const val FILE_HEADER_SIZE = 32
    private const val LARGE_HEADER_SIZE = 40
    private const val HIGH_SIZE_OFFSET = 32
    private const val HIGH_SHIFT = 32
    private const val BITS_PER_BYTE = 8
    private const val HEADER_MULTIPLIER = 2
    private const val LONG_BLOCK = 0x8000
    private const val LARGE_FILE = 0x0100
    private const val FILE_TYPE = 0x74
    private const val END_TYPE = 0x7b
    private const val UINT_MASK = 0xffffffffL
}
