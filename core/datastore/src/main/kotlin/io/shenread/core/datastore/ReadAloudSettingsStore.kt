package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.settings.ReadAloudSettings
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.readAloudStore by preferencesDataStore(name = "read_aloud_settings")

@Singleton
class ReadAloudSettingsStore @Inject constructor(@ApplicationContext private val context: Context) {
    val settings = context.readAloudStore.data.map {
        ReadAloudSettings(it[ENGINE].orEmpty(), it[VOICE].orEmpty(), it[RATE] ?: 1f).normalized()
    }

    suspend fun update(settings: ReadAloudSettings) {
        val value = settings.normalized()
        context.readAloudStore.edit {
            it[ENGINE] = value.engine
            it[VOICE] = value.voice
            it[RATE] = value.rate
        }
    }

    private companion object {
        val ENGINE = stringPreferencesKey("engine")
        val VOICE = stringPreferencesKey("voice")
        val RATE = floatPreferencesKey("rate")
    }
}
