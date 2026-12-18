package io.shenread.core.archive

import java.io.File
import java.io.RandomAccessFile

/** Reject RAR volume flags even when the first volume contains a complete, readable image. */
internal object StandaloneArchiveGuard {
    fun validate(file: File) {
        val bytes = RandomAccessFile(file, "r").use { input ->
            ByteArray(minOf(input.length(), PREFIX_SIZE.toLong()).toInt()).also { input.readFully(it) }
        }
        val format = ArchiveFormat.detect(bytes)
        require(format != null) { "压缩包文件头无效" }
        if (format != ArchiveFormat.RAR) return
        if (bytes[RAR_VERSION_OFFSET] == 0.toByte()) {
            require(bytes.size >= RAR4_MINIMUM && bytes[RAR4_TYPE_OFFSET] == RAR4_MAIN_TYPE.toByte()) {
                "RAR 主头无效"
            }
            require(bytes[RAR4_FLAGS_OFFSET].toInt() and VOLUME_FLAG == 0) { VOLUME_MESSAGE }
        } else {
            val cursor = Varints(bytes, RAR5_HEADER_OFFSET)
            require(cursor.read() <= MAX_HEADER_BYTES) { "RAR 主头过大" }
            val type = cursor.read()
            if (type == RAR5_ENCRYPTION_TYPE) return
            require(type == RAR5_MAIN_TYPE) { "RAR 主头无效" }
            val flags = cursor.read()
            if (flags and EXTRA_FLAG != 0L) cursor.read()
            if (flags and DATA_FLAG != 0L) cursor.read()
            require(cursor.read() and VOLUME_FLAG.toLong() == 0L) { VOLUME_MESSAGE }
        }
    }

    private class Varints(private val bytes: ByteArray, private var offset: Int) {
        fun read(): Long {
            var value = 0L
            for (shift in 0..MAX_SHIFT step BITS) {
                require(offset < bytes.size) { "RAR 主头被截断" }
                val byte = bytes[offset++].toInt() and BYTE_MASK
                value = value or ((byte and VALUE_MASK).toLong() shl shift)
                if (byte and CONTINUATION == 0) return value
            }
            error("RAR 主头整数过大")
        }
    }
    private const val PREFIX_SIZE = 128
    private const val RAR_VERSION_OFFSET = 6
    private const val RAR4_MINIMUM = 14
    private const val RAR4_TYPE_OFFSET = 9
    private const val RAR4_FLAGS_OFFSET = 10
    private const val RAR4_MAIN_TYPE = 0x73
    private const val RAR5_HEADER_OFFSET = 12
    private const val RAR5_MAIN_TYPE = 1L
    private const val RAR5_ENCRYPTION_TYPE = 4L
    private const val MAX_HEADER_BYTES = 64 * 1024
    private const val VOLUME_FLAG = 1
    private const val EXTRA_FLAG = 1L
    private const val DATA_FLAG = 2L
    private const val MAX_SHIFT = 56
    private const val BITS = 7
    private const val BYTE_MASK = 255
    private const val VALUE_MASK = 127
    private const val CONTINUATION = 128
    private const val VOLUME_MESSAGE = "暂不支持分卷压缩包，请合并为单个 RAR／7z 后导入"
}
