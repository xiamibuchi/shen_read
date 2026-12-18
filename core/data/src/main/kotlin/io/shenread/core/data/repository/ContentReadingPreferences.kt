package io.shenread.core.data.repository

import javax.inject.Inject
import javax.inject.Singleton

/** Small device-local display/default scheduling preferences; source rules remain portable. */
@Singleton
class ContentReadingPreferences @Inject constructor(private val store: io.shenread.core.datastore.ContentReadingStore) {
    val zoom = store.zoom
    val interval = store.interval
    suspend fun update(zoom: Int, interval: Int) = store.update(zoom, interval)
    companion object {
        val INTERVALS = io.shenread.core.datastore.ContentReadingStore.INTERVALS
    }
}
