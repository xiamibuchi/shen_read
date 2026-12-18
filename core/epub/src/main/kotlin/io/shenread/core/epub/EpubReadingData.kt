@file:Suppress("MagicNumber")

package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.EpubMetadata
import java.security.MessageDigest

/** Serializable value data, never a Publication, service, handle, view or reading-progress writer. */
internal data class EpubReadingData(
    val metadata: EpubMetadata,
    val renderOrder: List<EpubLocation>,
    val positions: List<List<EpubLocation>>,
) {
    @Volatile private var nativePositions: List<List<org.readium.r2.shared.publication.Locator>>? = null

    /** Derived value objects only; convert once per in-memory snapshot, never retain a service. */
    fun preparedPositions(): List<List<org.readium.r2.shared.publication.Locator>> {
        nativePositions?.let { return it }
        return synchronized(this) {
            nativePositions ?: positions.map { group -> group.map { requireNotNull(it.toReadium()) } }
                .also { nativePositions = it }
        }
    }
    fun weight(): Long {
        var result = 128L + (metadata.title.length + metadata.author.length) * 2L
        fun location(value: EpubLocation) {
            result += 384L + 2L * (
                value.href.length + value.mediaType.length + (value.title?.length ?: 0) +
                    value.fragments.sumOf { it.length.toLong() } + (value.cssSelector?.length ?: 0) +
                    (value.before?.length ?: 0) + (value.highlight?.length ?: 0) + (value.after?.length ?: 0)
                )
        }
        fun toc(value: io.shenread.core.model.book.EpubTocEntry) {
            result += 64L + value.title.length * 2L
            value.location?.let(::location)
            value.children.forEach(::toc)
        }
        metadata.readingOrder.forEach(::location)
        metadata.tableOfContents.forEach(::toc)
        renderOrder.forEach(::location)
        positions.forEach { group ->
            result += 32
            group.forEach(::location)
        }
        return result
    }
}

internal data class EpubReadingKey(
    val revision: String,
    val bytes: Long,
    val modified: Long,
    val engineVersion: String,
    val chunkVersion: String,
    val manifest: String,
    val rulesVersion: Int = 2,
    val owner: String = revision,
) {
    val stamp: String get() = listOf(
        owner,
        revision,
        bytes.toString(),
        modified.toString(),
        engineVersion,
        chunkVersion,
        manifest,
        rulesVersion.toString(),
    ).joinToString("\u0000")
    val fileName: String get() = readingOwnerPrefix(owner) + sha256(stamp.toByteArray()) + ".cache"
}

internal fun readingOwnerPrefix(owner: String) = sha256(owner.toByteArray()) + "-"

internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it) }
