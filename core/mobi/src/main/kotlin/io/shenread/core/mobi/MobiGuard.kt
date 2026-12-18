package io.shenread.core.mobi

import java.io.File
import java.io.RandomAccessFile

/** Container and allocation checks only. MOBI decompression and parsing belong to the engine. */
internal object MobiGuard {
    const val MAX_FILE_BYTES = MobiConverters.MAX_INPUT_BYTES
    private const val MAX_TEXT_BYTES = 16L * 1024 * 1024
    private const val PDB_HEADER_SIZE = 78L
    private const val RECORD_ENTRY_SIZE = 8L
    private const val PALMDOC_SIZE = 16L
    private const val MIN_MOBI_HEADER = 116
    private const val BOOK_MOBI = 0x424F4F4B4D4F4249L
    private const val MOBI_MAGIC = 0x4D4F4249
    private const val TYPE_OFFSET = 60L
    private const val RECORD_COUNT_OFFSET = 76L
    private const val TEXT_LENGTH_OFFSET = 4L
    private const val ENCRYPTION_OFFSET = 12L

    fun validate(file: File, maxTextBytes: Long = MAX_TEXT_BYTES) {
        require(file.length() in PDB_HEADER_SIZE..MAX_FILE_BYTES) { "MOBI 原件无效或超过 128 MiB" }
        RandomAccessFile(file, "r").use { input ->
            input.seek(TYPE_OFFSET)
            require(input.readLong() == BOOK_MOBI) { "不是有效的 MOBI／AZW／AZW3 文件" }
            input.seek(RECORD_COUNT_OFFSET)
            val count = input.readUnsignedShort()
            require(count > 1) { "MOBI 缺少正文记录" }
            val start = PDB_HEADER_SIZE + count * RECORD_ENTRY_SIZE
            require(start < input.length()) { "MOBI 记录表损坏" }
            val offsets = LongArray(count) {
                input.seek(PDB_HEADER_SIZE + it * RECORD_ENTRY_SIZE)
                input.readInt().toLong() and 0xffffffffL
            }
            require(offsets.first() >= start && offsets.last() < input.length()) { "MOBI 记录越界" }
            require((1 until count).all { offsets[it] > offsets[it - 1] }) { "MOBI 记录顺序无效" }
            validateHeader(input, offsets[0], offsets[1], maxTextBytes)
            // A combo file can carry a second protected KF8 header. Never fall back around DRM.
            offsets.forEachIndexed { index, offset ->
                val end = offsets.getOrNull(index + 1) ?: input.length()
                if (end - offset >= PALMDOC_SIZE + MIN_MOBI_HEADER) {
                    input.seek(offset + PALMDOC_SIZE)
                    if (input.readInt() == MOBI_MAGIC) validateHeader(input, offset, end, maxTextBytes)
                }
            }
        }
    }

    private fun validateHeader(input: RandomAccessFile, offset: Long, end: Long, maxTextBytes: Long) {
        require(end - offset >= PALMDOC_SIZE + MIN_MOBI_HEADER) { "MOBI 头部不完整" }
        input.seek(offset + ENCRYPTION_OFFSET)
        require(input.readUnsignedShort() == 0) { "此 MOBI 受 DRM 保护，暂不支持，请使用无 DRM 原件" }
        input.seek(offset + TEXT_LENGTH_OFFSET)
        val textLength = input.readInt().toLong() and 0xffffffffL
        require(textLength in 1..maxTextBytes) { "Kindle 内容无效或超过 " + maxTextBytes / MIB + " MiB，请使用分卷文件" }
        input.seek(offset + PALMDOC_SIZE)
        require(input.readInt() == MOBI_MAGIC) { "MOBI 头部损坏" }
        val length = input.readInt().toLong() and 0xffffffffL
        require(length >= MIN_MOBI_HEADER && offset + PALMDOC_SIZE + length <= end) { "MOBI 头部长度无效" }
    }
    private const val MIB = 1024 * 1024
}
