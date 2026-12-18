package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.source.SourceSubscriptionAutoSettings
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.sourceSubscriptions by preferencesDataStore(name = "source_subscriptions")

@Singleton
class SourceSubscriptionStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val key = stringPreferencesKey("subscriptions")
    private val enabledKey = booleanPreferencesKey("auto_enabled")
    private val intervalKey = longPreferencesKey("auto_interval_hours")
    private val wifiKey = booleanPreferencesKey("auto_wifi_only")
    val json = context.sourceSubscriptions.data.map { it[key] ?: "[]" }
    val autoSettings = context.sourceSubscriptions.data.map { values ->
        SourceSubscriptionAutoSettings(
            values[enabledKey] ?: false,
            (values[intervalKey] ?: 24L).takeIf { it in SourceSubscriptionAutoSettings.intervals } ?: 24L,
            values[wifiKey] ?: true,
        )
    }

    suspend fun saveAutoSettings(settings: SourceSubscriptionAutoSettings) {
        require(settings.intervalHours in SourceSubscriptionAutoSettings.intervals) { "请选择支持的更新周期" }
        context.sourceSubscriptions.edit {
            it[enabledKey] = settings.enabled
            it[intervalKey] = settings.intervalHours
            it[wifiKey] = settings.wifiOnly
        }
    }

    suspend fun update(transform: (String) -> String) {
        context.sourceSubscriptions.edit { it[key] = transform(it[key] ?: "[]") }
    }
}
