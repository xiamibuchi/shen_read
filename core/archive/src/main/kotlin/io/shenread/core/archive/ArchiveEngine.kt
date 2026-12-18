package io.shenread.core.archive

import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile

/** Backend-neutral metadata. Entry names, never native handles, identify persisted pages. */
data class ArchiveItem(val name: String, val size: Long, val directory: Boolean)

data class ArchiveLimits(
    val entries: Int = DEFAULT_ENTRIES,
    val entryBytes: Long = DEFAULT_ENTRY_BYTES,
    val totalBytes: Long = DEFAULT_TOTAL_BYTES,
) {
    private companion object {
        const val DEFAULT_ENTRIES = 50_000
        const val DEFAULT_ENTRY_BYTES = 128L * 1024 * 1024
        const val DEFAULT_TOTAL_BYTES = 8L * 1024 * 1024 * 1024
    }
}

interface ArchiveEngine {
    fun inspect(file: File, check: () -> Unit): List<ArchiveItem>
    fun extract(file: File, item: ArchiveItem, output: OutputStream, check: () -> Unit)
    fun openExtraction(file: File): ArchiveExtraction
}

/** One replaceable decoder cursor. Forward reads reuse solid dictionaries; callers own its lifetime. */
interface ArchiveExtraction : java.io.Closeable {
    fun extract(item: ArchiveItem, output: OutputStream, check: () -> Unit)
}

object ArchiveEngines {
    fun create(limits: ArchiveLimits = ArchiveLimits()): ArchiveEngine = LibarchiveEngine(limits)
    fun forFile(file: File, limits: ArchiveLimits = ArchiveLimits()): ArchiveEngine =
        if (ArchiveFormat.detect(file) != null) create(limits) else ZipArchiveEngine(limits)
}

/** Only complete signatures match; ordinary text beginning with 7z or Rar! stays text. */
enum class ArchiveFormat {
    RAR,
    SEVEN_ZIP,
    ;

    @Suppress("MagicNumber") // Published binary format signatures.
    companion object {
        fun detect(file: File): ArchiveFormat? = RandomAccessFile(file, "r").use { input ->
            val bytes = ByteArray(minOf(input.length(), 8L).toInt())
            input.readFully(bytes)
            detect(bytes)
        }
        fun detect(prefix: ByteArray): ArchiveFormat? = when {
            prefix.startsWith(RAR4) || prefix.startsWith(RAR5) -> RAR
            prefix.startsWith(SEVEN) -> SEVEN_ZIP
            else -> null
        }
        private fun ByteArray.startsWith(signature: ByteArray) = size >= signature.size &&
            signature.indices.all { this[it] == signature[it] }
        private val RAR4 = byteArrayOf(82, 97, 114, 33, 26, 7, 0)
        private val RAR5 = byteArrayOf(82, 97, 114, 33, 26, 7, 1, 0)
        private val SEVEN = byteArrayOf(55, 122, -68, -81, 39, 28)
    }
}
