package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.settings.AppAppearance
import io.shenread.core.model.settings.AppDarkMode
import io.shenread.core.model.settings.AppTheme
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.appearanceDataStore by preferencesDataStore(name = "app_appearance")

@Singleton
class AppearanceSettingsStore @Inject constructor(@ApplicationContext private val context: Context) {
    val settings = context.appearanceDataStore.data.map { prefs ->
        AppAppearance(
            theme = prefs[THEME]?.let { value -> AppTheme.entries.firstOrNull { it.name == value } }
                ?: if (prefs[DYNAMIC_COLOR] != false) AppTheme.SYSTEM else AppTheme.GREEN,
            darkMode = prefs[DARK_MODE]?.let { value -> AppDarkMode.entries.firstOrNull { it.name == value } }
                ?: AppDarkMode.SYSTEM,
        )
    }
    val dynamicColor = settings.map { it.theme == AppTheme.SYSTEM }

    suspend fun setDynamicColor(enabled: Boolean) {
        setTheme(if (enabled) AppTheme.SYSTEM else AppTheme.GREEN)
    }

    suspend fun setTheme(theme: AppTheme) {
        context.appearanceDataStore.edit { it[THEME] = theme.name }
    }

    suspend fun setDarkMode(mode: AppDarkMode) {
        context.appearanceDataStore.edit { it[DARK_MODE] = mode.name }
    }

    private companion object {
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val THEME = stringPreferencesKey("theme")
        val DARK_MODE = stringPreferencesKey("dark_mode")
    }
}
