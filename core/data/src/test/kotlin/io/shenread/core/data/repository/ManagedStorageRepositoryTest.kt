package io.shenread.core.data.repository

import android.content.Context
import com.google.common.truth.Truth.assertThat
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.contracts.repository.StoragePlatform
import io.shenread.core.database.dao.ChapterDao
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.StorageKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ManagedStorageRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val chapters = mockk<ChapterDao>(relaxed = true)
    private val platform = mockk<StoragePlatform>(relaxed = true)

    private fun repository(): ManagedStorageRepository {
        val context = mockk<Context>()
        every { context.cacheDir } returns temporary.newFolder("cache")
        every { context.filesDir } returns temporary.newFolder("files")
        every { context.noBackupFilesDir } returns temporary.newFolder("no-backup")
        return ManagedStorageRepository(context, chapters, platform, CacheMaintenanceGate(), Dispatchers.Unconfined)
    }

    @Test fun `persistent reading cache is counted and cleared without removing original books`() = runTest {
        val repository = repository()
        val cache = File(temporary.root, "no-backup/epub-reading-cache/" + "a".repeat(64) + ".cache").apply {
            parentFile?.mkdirs()
            writeText("cached navigation and positions")
        }
        val original = File(temporary.root, "files/local-publications/book/archive.zip").apply {
            parentFile?.mkdirs()
            writeText("original")
        }
        assertThat(repository.snapshot().temporaryBytes).isAtLeast(cache.length())
        repository.clear(StorageKind.TEMPORARY)
        assertThat(cache.exists()).isFalse()
        assertThat(original.readText()).isEqualTo("original")
    }

    @Test fun `image cleanup removes offline images but preserves local originals and unrelated cache`() = runTest {
        val repository = repository()
        val local = File(temporary.root, "files/local-books/original.txt").apply {
            parentFile?.mkdirs()
            writeText("local")
        }
        val image = File(temporary.root, "files/book-images/one.png").apply {
            parentFile?.mkdirs()
            writeText("image")
        }
        val media = File(temporary.root, "cache/book-media/one").apply {
            parentFile?.mkdirs()
            writeText("media")
        }
        repository.clear(StorageKind.IMAGES)
        assertThat(image.exists()).isFalse()
        assertThat(local.readText()).isEqualTo("local")
        assertThat(media.exists()).isTrue()
        coVerify {
            platform.cancelDownloads(null)
            platform.clearImageCache()
        }
    }

    @Test fun `single book clear targets only network content and never deletes chapter rows`() = runTest {
        repository().clear(StorageKind.CHAPTERS, BookId("book"))
        coVerify { chapters.clearNetworkContents("book") }
        coVerify(exactly = 0) { chapters.deleteChapters(any()) }
        coVerify { platform.cancelDownloads(BookId("book")) }
    }

    @Test fun `temporary cleanup excludes Coil media and all local assets`() = runTest {
        val repository = repository()
        val temp = File(temporary.root, "cache/unpack/chunk").apply {
            parentFile?.mkdirs()
            writeText("temp")
        }
        val image = File(temporary.root, "cache/image_cache/one").apply {
            parentFile?.mkdirs()
            writeText("image")
        }
        val media = File(temporary.root, "cache/book-media/one").apply {
            parentFile?.mkdirs()
            writeText("media")
        }
        repository.clear(StorageKind.TEMPORARY)
        assertThat(temp.exists()).isFalse()
        assertThat(image.exists()).isTrue()
        assertThat(media.exists()).isTrue()
    }
}
