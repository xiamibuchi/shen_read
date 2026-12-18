package io.shenread.feature.bookshelf

import androidx.test.core.app.ApplicationProvider
import io.shenread.core.datastore.BookshelfSettingsStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfOrderPersistenceTest {
    @Test fun ordersAreSavedSeparatelyForEachGroup() = runBlocking {
        val store = BookshelfSettingsStore(ApplicationProvider.getApplicationContext())
        val previousSort = store.sort.first()
        store.setManualOrder(391, listOf("a", "b"))
        store.setManualOrder(392, listOf("c", "d"))
        val reopened = BookshelfSettingsStore(ApplicationProvider.getApplicationContext())
        assertEquals(listOf("a", "b"), reopened.manualOrder(391).first())
        assertEquals(listOf("c", "d"), reopened.manualOrder(392).first())
        assertEquals(previousSort, reopened.sort.first())
        assertTrue(reopened.manualOrderTime(391).first() > 0)
    }
}
