package io.shenread.core.datastore

import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookshelfOrderMigrationTest {
    @Test fun legacyOrdersGetOneCutoffAndExistingCutoffsRemainUnchanged() = runBlocking {
        val order = stringPreferencesKey("manual_order_0")
        val time = longPreferencesKey("manual_time_0")
        val existing = longPreferencesKey("manual_time_12")
        val migration = BookshelfOrderMigration { 500L }
        val data = mutablePreferencesOf(
            order to """["b","a"]""",
            stringPreferencesKey("manual_order_12") to "[]",
            existing to 100L,
        )
        assertTrue(migration.shouldMigrate(data))
        val migrated = migration.migrate(data)
        assertEquals(500L, migrated[time])
        assertEquals(100L, migrated[existing])
        assertEquals(data[order], migrated[order])
        assertFalse(migration.shouldMigrate(migrated))
    }
}
