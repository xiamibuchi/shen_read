package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.book.LrcLyrics
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

private val Context.lyricOffsets by preferencesDataStore(name = "lyric_offsets")

/** Signed delay, keyed by source, episode and lyric content identity. */
@Singleton
class LyricOffsetStore @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun read(key: String): Long = (context.lyricOffsets.data.first()[longPreferencesKey(key)] ?: 0L)
        .coerceIn(-LrcLyrics.MAX_DELAY_MS, LrcLyrics.MAX_DELAY_MS)

    suspend fun save(key: String, delayMs: Long) {
        context.lyricOffsets.edit {
            val preference = longPreferencesKey(key)
            if (delayMs == 0L) {
                it.remove(preference)
            } else {
                it[preference] = delayMs.coerceIn(-LrcLyrics.MAX_DELAY_MS, LrcLyrics.MAX_DELAY_MS)
            }
        }
    }
}
