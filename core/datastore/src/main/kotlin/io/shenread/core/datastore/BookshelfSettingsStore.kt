package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.book.BookshelfSort
import io.shenread.core.model.book.ShelfDensity
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import javax.inject.Inject
import javax.inject.Singleton

private val Context.shelfSettings by preferencesDataStore(
    name = "bookshelf_settings",
    produceMigrations = { listOf(BookshelfOrderMigration()) },
)

@Singleton
class BookshelfSettingsStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val sortKey = stringPreferencesKey("sort")
    private val listKey = booleanPreferencesKey("list_mode")
    private val densityKey = stringPreferencesKey("density")
    private val titleLinesKey = androidx.datastore.preferences.core.intPreferencesKey("title_lines")
    private val showAuthorKey = booleanPreferencesKey("show_author")
    private val showDetailsKey = booleanPreferencesKey("show_details")
    private val showMainBadgeKey = booleanPreferencesKey("show_main_badge")
    val sort = context.shelfSettings.data.map { prefs ->
        BookshelfSort.entries.firstOrNull { it.name == prefs[sortKey] } ?: BookshelfSort.RECENT_READ
    }
    val listMode = context.shelfSettings.data.map { it[listKey] ?: false }
    val density = context.shelfSettings.data.map { prefs ->
        runCatching { ShelfDensity.valueOf(prefs[densityKey].orEmpty()) }.getOrDefault(ShelfDensity.NORMAL)
    }
    val titleLines = context.shelfSettings.data.map { prefs ->
        prefs[titleLinesKey]?.takeIf { it in 0..3 }
            ?: runCatching {
                ShelfDensity.valueOf(prefs[densityKey].orEmpty()).defaultTitleLines
            }.getOrDefault(ShelfDensity.NORMAL.defaultTitleLines)
    }
    val showAuthor = context.shelfSettings.data.map { it[showAuthorKey] ?: true }
    val showDetails = context.shelfSettings.data.map { it[showDetailsKey] ?: true }
    val showMainBadge = context.shelfSettings.data.map { it[showMainBadgeKey] ?: true }
    fun manualOrder(group: Long) = context.shelfSettings.data.map { prefs ->
        val value = prefs[stringPreferencesKey("manual_order_$group")] ?: "[]"
        runCatching {
            val array = JSONArray(value)
            (0 until array.length()).map { array.getString(it) }
        }.getOrDefault(emptyList())
    }
    fun manualOrderTime(group: Long) = context.shelfSettings.data.map {
        it[longPreferencesKey("manual_time_$group")] ?: 0L
    }
    val pinnedGroups = manualOrder(Long.MIN_VALUE)
    suspend fun setPinnedGroups(ids: List<String>) {
        context.shelfSettings.edit {
            it[stringPreferencesKey("manual_order_${Long.MIN_VALUE}")] = JSONArray(ids).toString()
        }
    }
    suspend fun setManualOrder(group: Long, ids: List<String>, snapshotAt: Long = System.currentTimeMillis()) {
        context.shelfSettings.edit {
            it[stringPreferencesKey("manual_order_$group")] = JSONArray(ids).toString()
            it[longPreferencesKey("manual_time_$group")] = snapshotAt
        }
    }
    suspend fun setSort(sort: BookshelfSort) {
        context.shelfSettings.edit { it[sortKey] = sort.name }
    }
    suspend fun setListMode(enabled: Boolean) {
        context.shelfSettings.edit { it[listKey] = enabled }
    }

    /** When the stored title count equals the old density default, follow the new default. */
    suspend fun setDensity(value: ShelfDensity) {
        context.shelfSettings.edit { prefs ->
            val old = runCatching { ShelfDensity.valueOf(prefs[densityKey].orEmpty()) }
                .getOrDefault(ShelfDensity.NORMAL)
            val lines = prefs[titleLinesKey]
            if (lines == null || lines == old.defaultTitleLines) {
                prefs[titleLinesKey] = value.defaultTitleLines
            }
            prefs[densityKey] = value.name
        }
    }

    suspend fun setTitleLines(value: Int) {
        require(value in 0..3)
        context.shelfSettings.edit { it[titleLinesKey] = value }
    }

    suspend fun setShowAuthor(value: Boolean) {
        context.shelfSettings.edit { it[showAuthorKey] = value }
    }

    suspend fun setShowDetails(value: Boolean) {
        context.shelfSettings.edit { it[showDetailsKey] = value }
    }

    suspend fun setShowMainBadge(value: Boolean) {
        context.shelfSettings.edit { it[showMainBadgeKey] = value }
    }
}
