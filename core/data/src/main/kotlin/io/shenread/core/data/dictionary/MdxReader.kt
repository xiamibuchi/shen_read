package io.shenread.core.data.dictionary

import org.bouncycastle.crypto.digests.RIPEMD128Digest
import java.io.Closeable
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.zip.Adler32
import java.util.zip.Inflater

/** Reads the MDict 1.x/2.x index and record blocks without holding the dictionary in memory. */
@Suppress("MagicNumber") // Byte offsets, masks and codec identifiers are fixed by the MDict binary format.
internal class MdxReader(private val file: RandomAccessFile) : Closeable {
    private val header = readHeader()
    private val version = attribute("GeneratedByEngineVersion").toDoubleOrNull() ?: 0.0
    private val modern = version >= 2
    private val encryption = when (val value = attribute("Encrypted").lowercase()) {
        "", "no" -> 0
        "yes" -> 1
        else -> value.toInt()
    }
    private val encoding = when (val value = attribute("Encoding").uppercase()) {
        "", "UTF8", "UTF-8" -> Charsets.UTF_8
        "UTF16", "UTF-16", "UTF-16LE" -> Charsets.UTF_16LE
        "GBK", "GB2312" -> Charset.forName("GB18030")
        else -> Charset.forName(value)
    }
    private val unit = if (encoding.name().startsWith("UTF-16")) 2 else 1
    val title = attribute("Title").take(200)

    init {
        require(header.startsWith("<Dictionary") && version >= 1 && version < 3) { "不支持此 MDict 版本" }
        require(encryption == 0 || encryption == 2) { "暂不支持需要注册密钥的 MDict 词典" }
    }

    private fun readHeader(): String {
        val bytes = readBytes(file.readInt().also { require(it in 2..MAX_HEADER) })
        checkChecksum(bytes, Integer.reverseBytes(file.readInt()))
        return String(bytes, Charsets.UTF_16LE).trim('\uFEFF', '\u0000', ' ', '\r', '\n')
    }

    private fun attribute(name: String): String =
        Regex("""(?:\s)$name\s*=\s*"([^"]*)"""").find(header)?.groupValues?.get(1).orEmpty()

    fun readKeys(add: (String, Long) -> Unit): Int {
        val dimensions = readBytes(if (modern) 40 else 16)
        val fields = ByteBuffer.wrap(dimensions)
        val count = fields.number().limited(MAX_BLOCKS)
        val total = fields.number().limited(MAX_ENTRIES)
        val decodedLength = if (modern) fields.number().limited(MAX_BLOCK_SIZE) else 0
        val indexLength = fields.number().limited(MAX_BLOCK_SIZE)
        val blocksLength = fields.number()
        if (modern) checkChecksum(dimensions, file.readInt())
        val indexBytes = readBytes(indexLength)
        val index = ByteBuffer.wrap(
            if (modern) {
                decode(if (encryption == 2) decryptIndex(indexBytes) else indexBytes, decodedLength)
            } else {
                indexBytes
            },
        )
        val blockStart = file.filePointer
        var read = 0
        repeat(count) {
            val entries = index.number().limited(MAX_ENTRIES - read)
            repeat(2) {
                val size = if (modern) index.short.toInt() and 0xffff else index.get().toInt() and 0xff
                index.position(index.position() + (size + if (modern) 1 else 0) * unit)
            }
            val compressed = index.number().limited(MAX_BLOCK_SIZE)
            val size = index.number().limited(MAX_BLOCK_SIZE)
            val block = ByteBuffer.wrap(decode(readBytes(compressed), size))
            repeat(entries) {
                val offset = block.number()
                require(offset >= 0)
                val start = block.position()
                while (block.remaining() >= unit && !terminator(block)) block.position(block.position() + unit)
                require(block.remaining() >= unit)
                val word = String(block.array(), start, block.position() - start, encoding)
                block.position(block.position() + unit)
                require(word.length <= MAX_HEADWORD)
                add(word, offset)
            }
            require(!block.hasRemaining())
            read += entries
        }
        require(read == total && !index.hasRemaining() && file.filePointer - blockStart == blocksLength)
        return total
    }

    /** Offsets must be supplied in ascending order. Duplicate offsets can share the same definition. */
    fun readRecords(total: Int, offsets: Iterator<Long>, add: (Long, String) -> Unit) {
        val count = number().limited(MAX_BLOCKS)
        require(number() == total.toLong())
        require(number() == count.toLong() * if (modern) 16 else 8)
        val compressedTotal = number()
        val sizes = List(count) { number().limited(MAX_BLOCK_SIZE) to number().limited(MAX_BLOCK_SIZE) }
        require(sizes.sumOf { it.first.toLong() } == compressedTotal)
        val length = sizes.sumOf { it.second.toLong() }
        val stream = RecordBlocks(sizes.iterator())
        var offset = if (offsets.hasNext()) offsets.next() else length
        while (offset < length) {
            val end = if (offsets.hasNext()) offsets.next() else length
            require(end in (offset + 1)..length)
            val bytes = stream.read(offset, end)
            add(offset, String(bytes, encoding).trimEnd('\u0000'))
            offset = end
        }
        require(!offsets.hasNext() && offset == length)
    }

    private inner class RecordBlocks(private val sizes: Iterator<Pair<Int, Int>>) {
        private var begin = 0L
        private var block = ByteArray(0)

        fun read(offset: Long, end: Long): ByteArray {
            var position = offset
            val bytes = ByteArray((end - offset).limited(MAX_DEFINITION))
            while (position < end) {
                while (position >= begin + block.size) {
                    begin += block.size
                    val (compressed, size) = sizes.next()
                    block = decode(readBytes(compressed), size)
                }
                val start = (position - begin).toInt()
                val count = minOf(block.size - start, (end - position).toInt())
                block.copyInto(bytes, (position - offset).toInt(), start, start + count)
                position += count
            }
            return bytes
        }
    }

    private fun terminator(block: ByteBuffer): Boolean {
        val position = block.position()
        return block[position] == 0.toByte() && (unit == 1 || block[position + 1] == 0.toByte())
    }

    private fun number(): Long = if (modern) file.readLong() else file.readInt().toLong() and 0xffffffffL
    private fun ByteBuffer.number(): Long = if (modern) long else int.toLong() and 0xffffffffL

    private fun readBytes(size: Int): ByteArray {
        require(file.length() - file.filePointer >= size)
        return ByteArray(size).also(file::readFully)
    }

    override fun close() = file.close()

    private companion object {
        const val MAX_HEADER = 256 * 1024
        const val MAX_BLOCK_SIZE = 32 * 1024 * 1024
        const val MAX_DEFINITION = 1024 * 1024
        const val MAX_BLOCKS = 200_000
        const val MAX_ENTRIES = 2_000_000
        const val MAX_HEADWORD = 8_192

        fun Long.limited(max: Int): Int {
            require(this in 0..max.toLong())
            return toInt()
        }

        fun checkChecksum(bytes: ByteArray, expected: Int) {
            val checksum = Adler32().apply { update(bytes) }
            require(checksum.value.toInt() == expected) { "MDict 校验失败" }
        }

        fun decode(bytes: ByteArray, size: Int): ByteArray {
            require(bytes.size >= 8)
            val source = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val compression = source.int
            val checksum = source.order(ByteOrder.BIG_ENDIAN).int
            val output = when (compression) {
                0 -> bytes.copyOfRange(8, bytes.size)

                2 -> {
                    val inflater = Inflater()
                    try {
                        val result = ByteArray(size)
                        inflater.setInput(bytes, 8, bytes.size - 8)
                        require(inflater.inflate(result) == size && inflater.finished() && inflater.remaining == 0)
                        result
                    } finally {
                        inflater.end()
                    }
                }

                else -> throw IllegalArgumentException("暂不支持此 MDict 压缩方式")
            }
            require(output.size == size)
            checkChecksum(output, checksum)
            return output
        }

        fun decryptIndex(bytes: ByteArray): ByteArray {
            require(bytes.size >= 8)
            val seed = bytes.copyOfRange(4, 8) + byteArrayOf(0x95.toByte(), 0x36, 0, 0)
            val digest = RIPEMD128Digest().apply { update(seed, 0, seed.size) }
            val key = ByteArray(digest.digestSize).also { digest.doFinal(it, 0) }
            var previous = 0x36
            for (i in 8 until bytes.size) {
                val encrypted = bytes[i].toInt() and 255
                val index = i - 8
                bytes[i] = (
                    ((encrypted ushr 4) or (encrypted shl 4)) xor previous xor index xor
                        key[index % key.size].toInt()
                    ).toByte()
                previous = encrypted
            }
            return bytes
        }
    }
}
