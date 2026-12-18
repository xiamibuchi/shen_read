package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

private val Context.mediaPositions by preferencesDataStore(name = "media_positions")

/** Device-local positions for independently addressable media, separate from article scroll. */
@Singleton
class MediaPositionStore @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun read(key: String): Long = context.mediaPositions.data.first()[longPreferencesKey(key)] ?: 0L
    suspend fun save(key: String, positionMs: Long) {
        context.mediaPositions.edit { it[longPreferencesKey(key)] = positionMs.coerceAtLeast(0L) }
    }
}
