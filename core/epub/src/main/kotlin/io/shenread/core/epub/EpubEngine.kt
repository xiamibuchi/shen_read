@file:OptIn(org.readium.r2.shared.InternalReadiumApi::class)

package io.shenread.core.epub

import android.content.Context
import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.BookSearchResult
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.EpubMetadata
import io.shenread.core.model.book.EpubNote
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.readium.r2.shared.publication.Layout
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.PositionsService
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.shared.publication.services.positionsServiceFactory
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.data.Container
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.shared.util.mediatype.MediaType
import org.readium.r2.shared.util.resource.Resource
import org.readium.r2.shared.util.toUrl
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.io.Closeable
import java.io.File
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

/** Replaceable boundary: SDK types never cross this interface. Call open on an IO dispatcher. */
interface EpubEngine {
    /** Metadata/cover callers can skip preparing the disposable, disk-backed reading resources. */
    suspend fun open(path: String, prepareReading: Boolean = true, revision: String? = null): EpubSession
}

// All operations share the same open document and engine lifecycle.
@Suppress("TooManyFunctions")
interface EpubSession : Closeable {
    /** Current original-publication manifest; browser resource access remains behind this owned boundary. */
    val webResources: List<EpubWebResource> get() = emptyList()
    suspend fun webResource(href: String): EpubWebAsset = error("此引擎暂不支持网页资源读取")
    val selection: StateFlow<EpubSelection?> get() = EMPTY_SELECTION
    suspend fun currentTextSelection(): EpubSelection? = selection.value
    fun selectAllText() = Unit
    fun clearTextSelection() = Unit
    fun showHighlights(highlights: List<io.shenread.core.model.book.Highlight>) = Unit
    val metadata: EpubMetadata
    suspend fun cover(maxEdge: Int): android.graphics.Bitmap? = null
    val reflowable: Boolean get() = true
    val image: StateFlow<io.shenread.core.model.book.EpubImage?> get() = EMPTY_IMAGE
    fun dismissImage() = Unit
    suspend fun copyImage(href: String, target: File): io.shenread.core.model.book.ReaderImageInfo =
        error("当前阅读引擎暂不支持保存图片")
    val note: StateFlow<EpubNote?> get() = EMPTY_NOTE
    fun dismissNote() = Unit
    fun previousNote() = Unit
    fun followNoteLink(id: Long, href: String) = Unit
    val searchable: Boolean get() = false
    fun search(query: BookSearchQuery): Flow<BookSearchResult> =
        flowOf(BookSearchResult(finished = true, error = "此阅读引擎暂不支持搜索"))
    fun go(location: EpubLocation): Boolean
    fun showSearchHit(location: EpubLocation): Boolean = go(location)
    fun clearSearchHighlight() = Unit

    /** Transient spoken-paragraph decoration; never changes native selection or reading position. */
    fun highlightReadAloud(location: EpubLocation?) = Unit
    suspend fun editingLocation(): EpubLocation? = null

    /** Last visible reading position, sampled synchronously before a renderer is paused or replaced. */
    fun captureReadingLocation(): EpubLocation? = null
    fun forward(): Boolean
    fun backward(): Boolean
    fun cancelPageTurn() = Unit
    fun preferences(settings: ReaderSettings)
}

private val EMPTY_NOTE: StateFlow<EpubNote?> = MutableStateFlow(null)
private val EMPTY_SELECTION: StateFlow<EpubSelection?> = MutableStateFlow(null)
private val EMPTY_IMAGE: StateFlow<io.shenread.core.model.book.EpubImage?> = MutableStateFlow(null)

object EpubEngines {
    fun create(context: Context): EpubEngine = ReadiumEpubEngine(context)
    suspend fun readingCacheBytes(context: Context): Long = EpubReadingCaches.maintenance(context).diskSize()
    suspend fun clearReadingCache(context: Context) = EpubReadingCaches.maintenance(context).clear()

    /** Called after removal of an app-owned publication directory; covers every corrected revision. */
    suspend fun removeBookCaches(context: Context, directory: File) {
        EpubReadingCaches.maintenance(context).removeOwner(directory.absolutePath)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            EpubChunkBook.removeOwner(context.cacheDir, directory.absolutePath)
        }
    }
    suspend fun retainBookCaches(context: Context, directories: Set<File>) {
        val owners = directories.map { it.absolutePath }.toSet()
        EpubReadingCaches.maintenance(context).retainOwners(owners)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            EpubChunkBook.retainOwners(context.cacheDir, owners)
        }
    }
}

internal class ReadiumEpubEngine(context: Context) : EpubEngine {
    private val context = context.applicationContext
    override suspend fun open(path: String, prepareReading: Boolean, revision: String?): EpubSession {
        Perf.mark("epub.engine.start")
        val http = DefaultHttpClient()
        val retriever = AssetRetriever(context.contentResolver, http)
        val asset = Perf.suspendSpan("epub.asset.retrieve") {
            retriever.retrieve(File(path).toUrl(isDirectory = false))
        }.getOrElse {
            error("无法读取 EPUB：${it.message}")
        }
        var publication: Publication? = null
        var original: Publication? = null
        var configured = false
        var transferred = false
        val appearance = EpubAppearanceAssets { asset -> context.assets.open(asset).use { it.readBytes() } }
        val job = currentCoroutineContext()
        val chunks = EpubChunkBook(context.cacheDir, File(path)) { job.ensureActive() }
        val rootStyles = EpubRootStyles(context.cacheDir, File(path)) { job.ensureActive() }
        try {
            val opened = Perf.suspendSpan("epub.publication.open") {
                PublicationOpener(
                    DefaultPublicationParser(context, httpClient = http, assetRetriever = retriever, pdfFactory = null),
                ).open(asset, allowUserInteraction = false, onCreatePublication = {
                    // Streamer may invoke a builder callback more than once. Never split synthetic parts again.
                    if (!configured) {
                        original = prepareRenderer(prepareReading, appearance, chunks, rootStyles)
                        configured = true
                    }
                })
            }.getOrElse { error("无法解析 EPUB：" + it.message) }
            publication = opened
            require(!opened.isRestricted) { "此 EPUB 受 DRM 保护，暂不支持导入" }
            require(opened.conformsTo(Publication.Profile.EPUB)) { "EPUB 容器或内容无效，请检查原件" }
            require(opened.readingOrder.isNotEmpty()) { "EPUB 没有可阅读的正文" }
            val data = prepareReadingData(context, path, revision, opened, original ?: opened, prepareReading)
            job.ensureActive()
            return Perf.span("epub.session.create") {
                ReadiumSession(opened, appearance, original ?: opened, chunks, data.metadata, data.renderOrder)
            }.also {
                revision?.let { revision -> EpubSpeechBooks.register(path, revision, it.speechBook) }
                transferred = true
                Perf.mark("epub.engine.ready")
            }
        } finally {
            if (!transferred) {
                publication?.close() ?: asset.close()
                original?.close()
                chunks.release()
                rootStyles.clear()
            }
        }
    }
}

private fun Publication.Builder.prepareRenderer(
    prepareReading: Boolean,
    appearance: EpubAppearanceAssets,
    chunks: EpubChunkBook,
    rootStyles: EpubRootStyles,
): Publication? {
    val sourceManifest = manifest
    if (prepareReading && sourceManifest.metadata.layout != Layout.FIXED) rootStyles.prepare(sourceManifest)
    val transformed = if (prepareReading) {
        Perf.span("epub.chunks.transform") {
            chunks.transform(sourceManifest)
        }
    } else {
        sourceManifest
    }
    val original = if (chunks.active) {
        Publication(
            sourceManifest,
            object : Container<Resource> by container {
                override fun close() = Unit
            },
        )
    } else {
        null
    }
    manifest = transformed
    container = appearance.wrap(chunks.wrap(rootStyles.wrap(container)))
    if (prepareReading) {
        val factory = servicesBuilder.positionsServiceFactory
        if (factory != null) {
            servicesBuilder.positionsServiceFactory = { serviceContext ->
                (factory(serviceContext) as? PositionsService)?.let(::PreparedEpubPositions)
            }
        }
    }
    return original
}

internal fun Locator.toApp(): EpubLocation = EpubLocation(
    href = href.toString(), mediaType = mediaType.toString(), title = title,
    fragments = locations.fragments, progression = locations.progression,
    totalProgression = locations.totalProgression, position = locations.position,
    cssSelector = locations["cssSelector"] as? String,
    before = text.before, highlight = text.highlight, after = text.after,
)

internal fun EpubLocation.toReadium(): Locator? {
    val url = Url(href) ?: return null
    val type = MediaType(mediaType) ?: return null
    return Locator(
        url,
        type,
        title,
        Locator.Locations(
            fragments,
            progression?.takeIf { it in 0.0..1.0 },
            position?.takeIf { it > 0 },
            totalProgression?.takeIf { it in 0.0..1.0 },
            cssSelector?.let { mapOf("cssSelector" to it) }.orEmpty(),
        ),
        Locator.Text(before, highlight, after),
    )
}
