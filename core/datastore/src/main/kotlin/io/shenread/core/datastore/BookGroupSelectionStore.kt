package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.groupDataStore by preferencesDataStore(name = "bookshelf_groups")

@Singleton
class BookGroupSelectionStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val key = longPreferencesKey("selected_group")
    val selectedGroup = context.groupDataStore.data.map { it[key] ?: 0L }
    suspend fun select(id: Long) {
        context.groupDataStore.edit { it[key] = id }
    }
}
