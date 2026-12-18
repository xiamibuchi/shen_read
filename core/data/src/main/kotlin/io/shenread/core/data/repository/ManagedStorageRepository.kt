package io.shenread.core.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.StoragePlatform
import io.shenread.core.contracts.repository.StorageRepository
import io.shenread.core.database.dao.ChapterDao
import io.shenread.core.epub.EpubEngines
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.BookStorage
import io.shenread.core.model.settings.StorageKind
import io.shenread.core.model.settings.StorageSnapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ManagedStorageRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val chapters: ChapterDao,
    private val platform: StoragePlatform,
    private val gate: CacheMaintenanceGate,
    @IoDispatcher private val io: CoroutineDispatcher,
) : StorageRepository {
    override suspend fun snapshot(): StorageSnapshot = withContext(io) {
        val books = chapters.storageByBook().map { BookStorage(BookId(it.bookUrl), it.name, it.bytes, it.chapters) }
        StorageSnapshot(
            chapterBytes = books.sumOf { it.bytes },
            imageBytes = platform.imageCacheBytes() + size(File(context.filesDir, "book-images")) +
                size(File(context.cacheDir, "local-pages")),
            mediaBytes = platform.mediaCacheBytes(),
            temporaryBytes = temporaryFiles().sumOf(::size) + EpubEngines.readingCacheBytes(context),
            localAssetBytes =
                size(File(context.filesDir, "local-books")) + size(File(context.filesDir, "local-publications")),
            books = books,
        )
    }

    override suspend fun clear(kind: StorageKind, bookId: BookId?) = withContext(io) {
        platform.cancelDownloads(bookId)
        gate.exclusive {
            when (kind) {
                StorageKind.CHAPTERS -> chapters.clearNetworkContents(bookId?.value)

                StorageKind.IMAGES -> {
                    require(bookId == null) { "图片缓存暂只支持全局清理" }
                    platform.clearImageCache()
                    remove(File(context.filesDir, "book-images"))
                    remove(File(context.cacheDir, "local-pages"))
                }

                StorageKind.MEDIA -> platform.clearMediaCache()

                StorageKind.TEMPORARY -> {
                    EpubEngines.clearReadingCache(context)
                    temporaryFiles().forEach(::remove)
                }
            }
        }
    }

    // Only disposable task files are removable; app databases and files/local-books are excluded.
    private fun temporaryFiles(): List<File> = context.cacheDir.listFiles().orEmpty().filter {
        it.name != "book-media" && it.name != "local-pages" && !it.name.contains("image", ignoreCase = true) &&
            !it.name.contains("coil", ignoreCase = true)
    }

    private fun size(file: File): Long = if (file.isDirectory) {
        file.listFiles().orEmpty().sumOf(::size)
    } else {
        file.length()
    }

    private fun remove(file: File) {
        if (file.exists()) check(file.deleteRecursively()) { "部分缓存文件未能清理，请稍后重试" }
    }
}
