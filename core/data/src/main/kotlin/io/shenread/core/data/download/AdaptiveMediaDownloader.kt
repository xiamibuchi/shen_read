package io.shenread.core.data.download

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.StreamKey
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.database.entity.DownloadTaskEntity
import io.shenread.core.datastore.DownloadSettingsStore
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

data class MediaCheckpoint(val bytes: Long, val total: Long, val percent: Float)

/** Explicit offline media never shares the player's evictable browsing cache. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Singleton
class AdaptiveMediaDownloader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: DownloadSettingsStore,
) {
    private val cache by lazy {
        SimpleCache(File(context.filesDir, "offline-media"), NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
    }
    private val executor = Executors.newFixedThreadPool(3)
    private val articleCaches = java.util.concurrent.ConcurrentHashMap<String, SimpleCache>()

    /** Self-contained legacy indexes make subscription media portable in full article archives. */
    @Suppress("DEPRECATION")
    private fun storage(directory: File?): SimpleCache = if (directory == null) {
        cache
    } else {
        articleCaches.getOrPut(directory.canonicalPath) { SimpleCache(directory, NoOpCacheEvictor()) }
    }

    fun dataSource(id: Long, headers: Map<String, String>? = null, directory: File? = null): DataSource.Factory =
        cacheFactory(id, headers, directory = directory)

    private fun cacheFactory(
        id: Long,
        headers: Map<String, String>?,
        speedLimit: Long = 0L,
        directory: File? = null,
    ): CacheDataSource.Factory = CacheDataSource.Factory().setCache(storage(directory))
        .setCacheKeyFactory { spec -> "$id:" + (spec.key ?: spec.uri.toString()) }
        .apply {
            if (headers != null) {
                setUpstreamDataSourceFactory(
                    ThrottledDataSource.Factory(
                        io.shenread.core.data.source.SourceMediaHttp.factory()
                            .setDefaultRequestProperties(headers),
                        speedLimit,
                    ),
                )
            }
        }

    suspend fun download(
        task: DownloadTaskEntity,
        headers: Map<String, String>,
        saveTracks: suspend (String) -> Unit,
        directory: File? = null,
        progress: suspend (MediaCheckpoint) -> Unit,
    ) = coroutineScope {
        val speedLimit = settings.speedLimitBytesPerSecond.first().toLong()
        val factory = cacheFactory(task.id, headers, speedLimit, directory)
        val request = task.streamKeys?.let {
            DownloadRequest.Builder(task.id.toString(), Uri.parse(task.url))
                .setMimeType(task.mimeType).setStreamKeys(decodeStreamKeys(it)).build()
        }
            ?: prepare(task, factory).also { saveTracks(encodeStreamKeys(it.streamKeys)) }
        val downloader = DefaultDownloaderFactory(factory, executor).createDownloader(request)
        val updates = Channel<MediaCheckpoint>(Channel.CONFLATED)
        val writer = launch { for (update in updates) progress(update) }
        val cancellation = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                downloader.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) {
                downloader.download { total, bytes, percent -> updates.trySend(MediaCheckpoint(bytes, total, percent)) }
            }
        } finally {
            cancellation.cancel()
            updates.close()
            writer.join()
        }
    }

    private suspend fun prepare(task: DownloadTaskEntity, factory: DataSource.Factory): DownloadRequest =
        withContext(Dispatchers.Main.immediate) {
            val parameters = TrackSelectionParameters.Builder(context).apply {
                if (task.quality > 0) setMaxVideoSize(Int.MAX_VALUE, task.quality)
                setForceHighestSupportedBitrate(true)
            }.build()
            val item = MediaItem.Builder().setUri(task.url).setMimeType(task.mimeType).build()
            val helper = DownloadHelper.forMediaItem(
                item,
                parameters,
                androidx.media3.exoplayer.DefaultRenderersFactory(context),
                factory,
            )
            try {
                suspendCancellableCoroutine { continuation ->
                    helper.prepare(object : DownloadHelper.Callback {
                        override fun onPrepared(helper: DownloadHelper, value: Boolean) {
                            val result = runCatching {
                                // Live streams have no finite offline completion point.
                                check(!isLiveManifest(helper.manifest)) { "直播流暂不支持离线下载" }
                                helper.getDownloadRequest(task.id.toString(), null)
                            }
                            if (continuation.isActive) continuation.resumeWith(result)
                        }
                        override fun onPrepareError(helper: DownloadHelper, e: IOException) {
                            if (continuation.isActive) continuation.resumeWith(Result.failure(e))
                        }
                    })
                }
            } finally {
                helper.release()
            }
        }

    private fun isLiveManifest(manifest: Any?): Boolean = when (manifest) {
        is androidx.media3.exoplayer.hls.HlsManifest -> !manifest.mediaPlaylist.hasEndTag
        is androidx.media3.exoplayer.dash.manifest.DashManifest -> manifest.dynamic
        else -> false
    }

    suspend fun remove(id: Long) = withContext(Dispatchers.IO) {
        cache.keys.filter { it.startsWith("$id:") }.forEach(cache::removeResource)
    }
    suspend fun releaseDirectory(directory: File) = withContext(Dispatchers.IO) {
        articleCaches.remove(directory.canonicalPath)?.release()
        Unit
    }
}

/** Limits bytes read from an upstream media segment while leaving cached bytes untouched. */
private class ThrottledDataSource(private val delegate: DataSource, private val speedLimit: Long) : DataSource {
    private var startedAt = 0L
    private var bytesRead = 0L

    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
        startedAt = System.nanoTime()
        bytesRead = 0L
        return delegate.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = delegate.read(buffer, offset, length)
        if (count > 0 && speedLimit > 0) {
            bytesRead += count
            val expectedNanos = bytesRead * 1_000_000_000L / speedLimit
            val waitNanos = expectedNanos - (System.nanoTime() - startedAt)
            if (waitNanos > 0) java.util.concurrent.locks.LockSupport.parkNanos(waitNanos)
        }
        return count
    }

    override fun getUri(): Uri? = delegate.uri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

    override fun close() = delegate.close()

    class Factory(private val upstream: DataSource.Factory, private val speedLimit: Long) : DataSource.Factory {
        override fun createDataSource(): DataSource = ThrottledDataSource(upstream.createDataSource(), speedLimit)
    }
}

internal fun encodeStreamKeys(keys: List<StreamKey>): String = keys.joinToString(";") {
    "${it.periodIndex},${it.groupIndex},${it.streamIndex}"
}

fun decodeStreamKeys(value: String): List<StreamKey> = value.split(';').filter { it.isNotEmpty() }.map { key ->
    val indices = key.split(',').map(String::toInt)
    StreamKey(indices[0], indices[1], indices[2])
}
