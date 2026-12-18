package io.shenread.app.storage

import android.content.Context
import androidx.work.WorkManager
import coil3.SingletonImageLoader
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.StoragePlatform
import io.shenread.core.model.book.BookId
import io.shenread.feature.reader.media.BookMediaService
import io.shenread.sync.work.DownloadBookWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Platform owners remain in app; storage data code sees only the contract. */
@Singleton
class AndroidStoragePlatform @Inject constructor(
    @ApplicationContext private val context: Context,
    private val workManager: WorkManager,
) : StoragePlatform {
    override suspend fun imageCacheBytes(): Long = withContext(Dispatchers.IO) {
        SingletonImageLoader.get(context).diskCache?.size ?: 0
    }

    override suspend fun clearImageCache() = withContext(Dispatchers.IO) {
        val loader = SingletonImageLoader.get(context)
        io.shenread.core.ui.component.BookImageCacheEpoch.clear {
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        }
        Unit
    }

    override suspend fun mediaCacheBytes(): Long = withContext(Dispatchers.IO) {
        File(context.cacheDir, "book-media").walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    override suspend fun clearMediaCache() = BookMediaService.clearCachedMedia(context)

    override suspend fun cancelDownloads(bookId: BookId?) = withContext(Dispatchers.IO) {
        val operation = if (bookId == null) {
            // WorkManager automatically tags requests with the worker class, including pre-upgrade jobs.
            workManager.cancelAllWorkByTag(DownloadBookWorker::class.java.name)
        } else {
            workManager.cancelUniqueWork(DownloadBookWorker.uniqueWorkName(bookId.value))
        }
        operation.result.get()
        Unit
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class StoragePlatformModule {
    @Binds
    abstract fun bindsStoragePlatform(implementation: AndroidStoragePlatform): StoragePlatform
}
