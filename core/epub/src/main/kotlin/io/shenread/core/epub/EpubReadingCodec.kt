@file:Suppress("MagicNumber")

package io.shenread.core.epub

import io.shenread.core.model.book.*
import java.io.*
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest

/** Versioned, checksummed and bounded. No Java object deserialization or SDK-owned JSON. */
internal object EpubReadingCodec {
    const val MAX_BYTES = 8 * 1024 * 1024
    private const val VERSION = 1
    private const val MAGIC = 0x53485243
    private const val MAX_STRING = 256 * 1024
    private const val MAX_NODES = 100_000

    fun encode(key: EpubReadingKey, data: EpubReadingData): ByteArray {
        val bytes = object : ByteArrayOutputStream() {
            override fun write(value: Int) {
                checkSize(1)
                super.write(value)
            }
            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                checkSize(length)
                super.write(buffer, offset, length)
            }
            private fun checkSize(extra: Int) {
                if (count.toLong() + extra > MAX_BYTES) throw IOException("EPUB cache is too large")
            }
        }
        DataOutputStream(bytes).use { out ->
            val budget = Budget()
            out.string(key.stamp)
            out.string(data.metadata.title)
            out.string(data.metadata.author)
            out.locations(data.metadata.readingOrder, budget)
            out.toc(data.metadata.tableOfContents, budget, 0)
            out.locations(data.renderOrder, budget)
            out.writeInt(data.positions.size)
            budget.take(data.positions.size)
            data.positions.forEach { out.locations(it, budget) }
        }
        val payload = bytes.toByteArray()
        return ByteArrayOutputStream().also { envelope ->
            DataOutputStream(envelope).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                out.writeInt(payload.size)
                out.write(MessageDigest.getInstance("SHA-256").digest(payload))
                out.write(payload)
            }
        }.toByteArray()
    }

    fun decode(key: EpubReadingKey, bytes: ByteArray): EpubReadingData {
        if (bytes.size > MAX_BYTES + 44) throw IOException("EPUB cache is too large")
        val input = DataInputStream(ByteArrayInputStream(bytes))
        requireCache(input.readInt() == MAGIC && input.readInt() == VERSION)
        val size = input.readInt()
        requireCache(size in 0..MAX_BYTES && size == input.available() - 32)
        val digest = ByteArray(32).also(input::readFully)
        val payload = ByteArray(size).also(input::readFully)
        requireCache(MessageDigest.isEqual(digest, MessageDigest.getInstance("SHA-256").digest(payload)))
        return DataInputStream(ByteArrayInputStream(payload)).use { data ->
            val budget = Budget()
            requireCache(data.string() == key.stamp)
            val title = data.string()
            val author = data.string()
            val order = data.locations(budget)
            val toc = data.toc(budget, 0)
            val render = data.locations(budget)
            val groups = List(data.count(budget)) { data.locations(budget) }
            requireCache(data.available() == 0)
            EpubReadingData(EpubMetadata(title, author, order, toc), render, groups)
        }
    }

    private class Budget {
        private var used = 0L
        fun take(count: Int) {
            requireCache(count >= 0)
            used += count
            requireCache(used <= MAX_NODES)
        }
    }
    private fun requireCache(valid: Boolean) {
        if (!valid) throw IOException("Invalid EPUB reading cache")
    }
    private fun DataOutputStream.string(value: String) {
        requireCache(value.length <= MAX_STRING)
        val bytes = value.toByteArray(UTF_8)
        requireCache(bytes.size <= MAX_STRING)
        writeInt(bytes.size)
        write(bytes)
    }
    private fun DataInputStream.string(): String {
        val size = readInt()
        requireCache(size in 0..MAX_STRING && size <= available())
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(ByteArray(size).also(::readFully))).toString()
    }
    private fun DataOutputStream.optional(value: String?) {
        writeBoolean(value != null)
        value?.let { string(it) }
    }
    private fun DataInputStream.optional(): String? = if (readBoolean()) string() else null
    private fun DataOutputStream.fraction(value: Double?) {
        requireCache(value == null || (value.isFinite() && value in 0.0..1.0))
        writeBoolean(value != null)
        value?.let(::writeDouble)
    }
    private fun DataInputStream.fraction(): Double? = if (readBoolean()) {
        readDouble().also {
            requireCache(it.isFinite() && it in 0.0..1.0)
        }
    } else {
        null
    }
    private fun DataInputStream.count(budget: Budget): Int = readInt().also { budget.take(it) }
    private fun DataOutputStream.locations(values: List<EpubLocation>, budget: Budget) {
        budget.take(values.size)
        writeInt(values.size)
        values.forEach { location(it, budget) }
    }
    private fun DataInputStream.locations(budget: Budget): List<EpubLocation> = List(count(budget)) { location(budget) }
    private fun DataOutputStream.location(value: EpubLocation, budget: Budget) {
        string(value.href)
        string(value.mediaType)
        optional(value.title)
        budget.take(value.fragments.size)
        writeInt(value.fragments.size)
        value.fragments.forEach { string(it) }
        fraction(value.progression)
        fraction(value.totalProgression)
        requireCache(value.position?.let { it > 0 } != false)
        writeInt(value.position ?: -1)
        optional(value.cssSelector)
        optional(value.before)
        optional(value.highlight)
        optional(value.after)
    }
    private fun DataInputStream.location(budget: Budget): EpubLocation {
        val href = string()
        val type = string()
        val title = optional()
        val fragments = List(count(budget)) { string() }
        val progression = fraction()
        val total = fraction()
        val position = readInt()
        requireCache(href.isNotBlank() && type.isNotBlank() && (position == -1 || position > 0))
        return EpubLocation(
            href, type, title, fragments, progression, total, position.takeIf { it > 0 },
            optional(), optional(), optional(), optional(),
        )
    }
    private fun DataOutputStream.toc(values: List<EpubTocEntry>, budget: Budget, depth: Int) {
        requireCache(depth <= 65)
        budget.take(values.size)
        writeInt(values.size)
        values.forEach { value ->
            string(value.title)
            writeBoolean(value.location != null)
            value.location?.let { location(it, budget) }
            toc(value.children, budget, depth + 1)
        }
    }
    private fun DataInputStream.toc(budget: Budget, depth: Int): List<EpubTocEntry> {
        requireCache(depth <= 65)
        return List(count(budget)) {
            EpubTocEntry(
                string(),
                if (readBoolean()) location(budget) else null,
                toc(
                    budget,
                    depth + 1,
                ),
            )
        }
    }
}
