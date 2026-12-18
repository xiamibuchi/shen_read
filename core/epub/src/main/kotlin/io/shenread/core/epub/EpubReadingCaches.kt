@file:OptIn(org.readium.r2.shared.InternalReadiumApi::class)

package io.shenread.core.epub

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.PositionsService
import org.readium.r2.shared.publication.services.positionsByReadingOrder
import java.io.File
import java.security.MessageDigest
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

internal object EpubReadingCaches {
    private var cache: EpubReadingCache? = null
    private var directory: File? = null
    private var observed: EpubReadingCache? = null

    @Synchronized fun get(context: Context): EpubReadingCache {
        val created = maintenance(context)
        if (observed === created) return created
        context.applicationContext.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() = created.clearMemory()
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) created.clearMemory()
            }
        })
        observed = created
        return created
    }

    // Maintenance before the first open must share the same locks and memory as the reader.
    @Synchronized fun maintenance(context: Context): EpubReadingCache {
        val root = File(context.noBackupFilesDir, "epub-reading-cache")
        cache?.takeIf { directory == root }?.let { return it }
        return EpubReadingCache(root, event = {
            Perf.mark("epub.reading-cache.$it")
            if (it == "memory.hit" || it == "disk.hit") Perf.mark("epub.metadata.cache.hit")
        }, deferWrite = { work -> io.shenread.core.common.performance.readerStartupWork.defer(work) })
            .also {
                cache = it
                directory = root
            }
    }
}

internal suspend fun prepareReadingData(
    context: Context,
    path: String,
    revision: String?,
    publication: Publication,
    original: Publication,
    prepareReading: Boolean,
): EpubReadingData {
    suspend fun build(): EpubReadingData {
        Perf.mark("epub.metadata.cache.miss")
        val metadata = Perf.span("epub.metadata.original") { original.appMetadata() }
        val renderOrder = Perf.span("epub.metadata.render") {
            if (publication === original) metadata.readingOrder else publication.appReadingOrder()
        }
        val positions = if (prepareReading) {
            Perf.suspendSpan("epub.positions.compute") {
                publication.positionsByReadingOrder().map { group -> group.map { it.toApp() } }
            }
        } else {
            emptyList()
        }
        currentCoroutineContext().ensureActive()
        return EpubReadingData(metadata, renderOrder, positions)
    }
    val result = if (!prepareReading || revision == null) {
        build()
    } else {
        val source = File(path)
        val key = EpubReadingKey(
            revision,
            source.length(),
            source.lastModified(),
            BuildConfig.READIUM_VERSION,
            "$EPUB_CHUNK_CACHE_VERSION/$EPUB_CHUNK_INDEX_VERSION",
            readingManifestFingerprint(original, publication),
            owner = requireNotNull(source.absoluteFile.parentFile).path,
        )
        fun unchanged() = source.isFile && source.length() == key.bytes && source.lastModified() == key.modified
        EpubReadingCaches.get(context).getOrBuild(
            key,
            valid = { unchanged() && it.validFor(publication) },
            validMemory = { unchanged() },
            build = ::build,
        )
    }
    if (prepareReading) {
        Perf.suspendSpan("epub.positions.prepare") {
            (
                publication.findService(
                    PositionsService::class,
                ) as? PreparedEpubPositions
                )?.seed(result.preparedPositions())
            // Also warms unusual publications without the standard wrapped service on this IO open path.
            publication.positionsByReadingOrder()
        }
    }
    return result
}

private fun EpubReadingData.validFor(publication: Publication): Boolean {
    val hrefs = publication.readingOrder.map { it.href.toString().substringBefore('#') }
    if (renderOrder.map(EpubLocation::href) != hrefs) return false
    if (positions.isNotEmpty() && positions.size != hrefs.size) return false
    if (!positions.withIndex().all { (index, group) -> group.all { it.href == hrefs[index] } }) return false
    return try {
        preparedPositions()
        true
    } catch (_: IllegalArgumentException) {
        false
    }
}

private fun readingManifestFingerprint(original: Publication, rendered: Publication): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun add(value: String) {
        val bytes = value.toByteArray()
        digest.update(bytes.size.toString().toByteArray())
        digest.update(0.toByte())
        digest.update(bytes)
    }
    fun links(values: List<Link>, depth: Int = 0) {
        add(values.size.toString())
        values.forEach { link ->
            add(link.href.toString())
            add(link.mediaType?.toString().orEmpty())
            add(link.title.orEmpty())
            if (depth < MANIFEST_DEPTH) {
                links(link.alternates, depth + 1)
                links(link.children, depth + 1)
            }
        }
    }
    for (publication in listOf(original, rendered)) {
        add(publication.metadata.layout.toString())
        links(publication.readingOrder)
        links(publication.resources)
        links(publication.links)
        links(publication.tableOfContents)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private const val MANIFEST_DEPTH = 64
