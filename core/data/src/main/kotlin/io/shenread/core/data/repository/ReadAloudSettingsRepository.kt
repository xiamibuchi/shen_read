package io.shenread.core.data.repository

import io.shenread.core.datastore.ReadAloudSettingsStore
import io.shenread.core.model.settings.ReadAloudSettings
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReadAloudSettingsRepository @Inject constructor(private val store: ReadAloudSettingsStore) {
    val settings get() = store.settings
    suspend fun update(settings: ReadAloudSettings) = store.update(settings)
}
