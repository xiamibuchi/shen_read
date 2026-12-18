package io.shenread.core.datastore

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey

/** Preserve existing manual lists while allowing later reading to advance entries. */
internal class BookshelfOrderMigration(private val now: () -> Long = System::currentTimeMillis) :
    DataMigration<Preferences> {
    private fun missingTimes(data: Preferences): List<Preferences.Key<Long>> = data.asMap().keys.mapNotNull { key ->
        val group = key.name.removePrefix("manual_order_").toLongOrNull()
        if (key.name.startsWith("manual_order_") && group != null && group != Long.MIN_VALUE) {
            longPreferencesKey("manual_time_$group").takeIf { data[it] == null }
        } else {
            null
        }
    }
    override suspend fun shouldMigrate(currentData: Preferences) = missingTimes(currentData).isNotEmpty()
    override suspend fun migrate(currentData: Preferences): Preferences = currentData.toMutablePreferences().apply {
        val time = now()
        missingTimes(currentData).forEach { this[it] = time }
    }
    override suspend fun cleanUp() = Unit
}
