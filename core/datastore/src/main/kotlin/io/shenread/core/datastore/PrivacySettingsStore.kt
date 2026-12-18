package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.privacy.PrivacySettings
import io.shenread.core.model.privacy.PrivacyUnlockValidity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.privacySettings by preferencesDataStore(name = "privacy_settings")

@Singleton
class PrivacySettingsStore @Inject constructor(@ApplicationContext private val context: Context) {
    val settings: Flow<PrivacySettings> = context.privacySettings.data.map { prefs ->
        PrivacySettings(
            passwordConfigured = !prefs[PASSWORD_HASH].isNullOrBlank(),
            biometricEnabled = prefs[BIOMETRIC_ENABLED] ?: false,
            validity = runCatching {
                PrivacyUnlockValidity.valueOf(prefs[VALIDITY].orEmpty())
            }.getOrDefault(PrivacyUnlockValidity.AFTER_BACKGROUND),
            gracePeriodMs = (prefs[GRACE_PERIOD_MS] ?: PrivacySettings.DEFAULT_GRACE_PERIOD_MS)
                .coerceIn(0L, MAX_GRACE_PERIOD_MS),
        )
    }

    val verifier: Flow<Verifier?> = context.privacySettings.data.map { prefs ->
        val hash = prefs[PASSWORD_HASH]
        val salt = prefs[PASSWORD_SALT]
        if (hash.isNullOrBlank() || salt.isNullOrBlank()) null else Verifier(hash, salt)
    }

    val privateSources: Flow<Set<String>> = context.privacySettings.data.map { it[PRIVATE_SOURCES].orEmpty() }

    suspend fun setSourcePrivate(url: String, private: Boolean) {
        context.privacySettings.edit { prefs ->
            val sources = prefs[PRIVATE_SOURCES].orEmpty()
            prefs[PRIVATE_SOURCES] = if (private) sources + url else sources - url
        }
    }

    suspend fun setVerifier(hash: String, salt: String) {
        context.privacySettings.edit {
            it[PASSWORD_HASH] = hash
            it[PASSWORD_SALT] = salt
        }
    }

    suspend fun setBiometricEnabled(enabled: Boolean) {
        context.privacySettings.edit { it[BIOMETRIC_ENABLED] = enabled }
    }

    suspend fun setValidity(value: PrivacyUnlockValidity) {
        context.privacySettings.edit { it[VALIDITY] = value.name }
    }

    suspend fun setGracePeriod(ms: Long) {
        context.privacySettings.edit { it[GRACE_PERIOD_MS] = ms.coerceIn(0L, MAX_GRACE_PERIOD_MS) }
    }

    data class Verifier(val hash: String, val salt: String)

    private companion object {
        const val MAX_GRACE_PERIOD_MS = 15 * 60 * 1000L
        val PASSWORD_HASH = stringPreferencesKey("password_hash")
        val PASSWORD_SALT = stringPreferencesKey("password_salt")
        val BIOMETRIC_ENABLED = booleanPreferencesKey("biometric_enabled")
        val VALIDITY = stringPreferencesKey("unlock_validity")
        val GRACE_PERIOD_MS = longPreferencesKey("grace_period_ms")
        val PRIVATE_SOURCES = stringSetPreferencesKey("private_sources")
    }
}
