package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.contentReading by preferencesDataStore(name = "content_reading")

@Singleton
class ContentReadingStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val zoomKey = intPreferencesKey("text_zoom")
    private val intervalKey = intPreferencesKey("interval_hours")
    val zoom = context.contentReading.data.map { (it[zoomKey] ?: DEFAULT_ZOOM).coerceIn(MIN_ZOOM, MAX_ZOOM) }
    val interval = context.contentReading.data.map { it[intervalKey]?.takeIf { value -> value in INTERVALS } ?: 1 }
    suspend fun update(zoom: Int, interval: Int) {
        require(interval in INTERVALS) { "请选择支持的更新周期" }
        context.contentReading.edit {
            it[zoomKey] = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
            it[intervalKey] = interval
        }
    }
    companion object {
        private const val DEFAULT_ZOOM = 100
        private const val MIN_ZOOM = 75
        private const val MAX_ZOOM = 200
        val INTERVALS = listOf(1, 3, 6, 12, 24)
    }
}
