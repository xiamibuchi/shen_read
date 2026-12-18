package io.shenread.core.ui.component

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.intercept.Interceptor
import coil3.request.Options
import io.shenread.core.contracts.repository.BookImageRepository
import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.model.source.PreparedBookImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer
import java.io.IOException

/** Resolve source and rule version before memory/disk lookup, including requests from search. */
fun ImageLoader.Builder.bookImages(repository: BookImageRepository): ImageLoader.Builder = components {
    add(
        object : Interceptor {
            override suspend fun intercept(chain: Interceptor.Chain): coil3.request.ImageResult {
                val data = chain.request.data as? BookImageRequest ?: return chain.proceed()
                val prepared = repository.prepare(data)
                // Local covers retain Coil's native content/file/resource loaders.
                val resolvedData = if (prepared.url.startsWith("http://", true) ||
                    prepared.url.startsWith("https://", true) || prepared.url.startsWith("data:", true)
                ) {
                    prepared
                } else {
                    prepared.url
                }
                return chain.withRequest(
                    chain.request.newBuilder().data(resolvedData)
                        .memoryCacheKey(prepared.cacheKey).diskCacheKey(prepared.cacheKey).build(),
                ).proceed()
            }
        },
    )
    add(
        Fetcher.Factory<PreparedBookImage> { data, options, loader ->
            BookImageFetcher(data, options, loader, repository)
        },
    )
}

private class BookImageFetcher(
    private val data: PreparedBookImage,
    private val options: Options,
    private val loader: ImageLoader,
    private val repository: BookImageRepository,
) : Fetcher {
    override suspend fun fetch(): SourceFetchResult = withContext(Dispatchers.IO) {
        val epoch = BookImageCacheEpoch.current()
        val cache = loader.diskCache
        val cached = if (options.diskCachePolicy.readEnabled) cache?.openSnapshot(data.cacheKey) else null
        if (cached != null) {
            return@withContext SourceFetchResult(
                ImageSource(cached.data, cache!!.fileSystem, closeable = cached),
                mimeType = null,
                dataSource = DataSource.DISK,
            )
        }
        check(options.networkCachePolicy.readEnabled || data.url.startsWith("data:", true)) {
            "图片不在离线缓存中"
        }
        val bytes = repository.load(data)
        if (options.diskCachePolicy.writeEnabled) {
            BookImageCacheEpoch.writeIfCurrent(epoch) { writeCache(bytes) }
        }
        SourceFetchResult(
            ImageSource(Buffer().write(bytes), options.fileSystem),
            mimeType = null,
            dataSource = DataSource.NETWORK,
        )
    }

    private fun writeCache(bytes: ByteArray) {
        val cache = loader.diskCache ?: return
        val editor = cache.openEditor(data.cacheKey) ?: return
        try {
            cache.fileSystem.write(editor.data) { write(bytes) }
            editor.commit()
        } catch (_: IOException) {
            // A full/unavailable disk must not hide an otherwise valid downloaded image.
            editor.abort()
        }
    }
}
