package io.shenread.core.data.repository

import io.mockk.*
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.dao.BookDao
import io.shenread.core.datastore.ReaderSettingsStore
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class BookAppearanceDeletionTest {
    private val id = BookId("book")
    private val dao = mockk<BookDao>(relaxed = true)
    private val store = mockk<ReaderSettingsStore>(relaxed = true)

    @Test fun successfulBookRemovalClearsOnlyItsOverrideAfterTheBookIsDeleted() = runTest {
        coEvery { dao.getByUrl(id.value) } returns null
        val repository = OfflineFirstBookRepository(
            dao,
            StandardTestDispatcher(testScheduler),
            mockk<ShenReadDatabase>(),
            mockk(),
            mockk(),
            appearanceStore = store,
        )
        repository.remove(id)
        coVerifyOrder {
            dao.deleteByUrl(id.value)
            store.followGlobal(id)
        }
        coVerify(exactly = 0) { store.removeAsset(any(), any()) }
    }

    @Test fun failedRoomDeletionRetainsTheBookProfile() = runTest {
        coEvery { dao.getByUrl(id.value) } returns null
        coEvery { dao.deleteByUrl(id.value) } throws IOException("Room failed")
        val repository = OfflineFirstBookRepository(
            dao,
            StandardTestDispatcher(testScheduler),
            mockk<ShenReadDatabase>(),
            mockk(),
            mockk(),
            appearanceStore = store,
        )
        try {
            repository.remove(id)
            fail("Deletion failure swallowed")
        } catch (_: IOException) { }
        coVerify(exactly = 0) { store.followGlobal(any()) }
    }

    @Test fun preferenceCleanupFailureDoesNotMisreportACommittedBookDeletion() = runTest {
        coEvery { dao.getByUrl(id.value) } returns null
        coEvery { store.followGlobal(id) } throws IOException("Preference disk failed")
        val repository = OfflineFirstBookRepository(
            dao,
            StandardTestDispatcher(testScheduler),
            mockk<ShenReadDatabase>(),
            mockk(),
            mockk(),
            appearanceStore = store,
        )
        repository.remove(id)
        coVerify(exactly = 1) { dao.deleteByUrl(id.value) }
        coVerify(exactly = 1) { store.followGlobal(id) }
    }
}
