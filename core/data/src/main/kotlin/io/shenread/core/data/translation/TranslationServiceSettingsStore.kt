package io.shenread.core.data.translation

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.translation.TranslationProviderKind
import io.shenread.core.model.translation.TranslationResponseFormat
import io.shenread.core.model.translation.TranslationServiceSettings
import io.shenread.core.model.translation.translationLanguages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class ReadingTranslationChoice(val provider: TranslationProviderKind, val source: String, val target: String)

private val Context.translationServiceDataStore by preferencesDataStore(
    name = "translation_service",
    produceMigrations = { listOf(RetiredTranslationProviderMigration(it.noBackupFilesDir)) },
)

@Singleton
class TranslationServiceSettingsStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apiKeyStore: EncryptedTranslationApiKeyStore,
) {
    suspend fun migrateRetiredModels() {
        context.translationServiceDataStore.data.first()
    }

    val settings: Flow<TranslationServiceSettings> = context.translationServiceDataStore.data.map { preferences ->
        val apiKey = withContext(Dispatchers.IO) {
            apiKeyStore.read()
        }.ifBlank { preferences[LEGACY_API_KEY].orEmpty() }
        TranslationServiceSettings(
            provider = preferences[PROVIDER]?.let { value ->
                runCatching {
                    TranslationProviderKind.valueOf(value)
                }.getOrDefault(TranslationProviderKind.OPENAI_COMPATIBLE)
            } ?: TranslationProviderKind.OPENAI_COMPATIBLE,
            baseUrl = preferences[BASE_URL] ?: "https://api.openai.com/v1",
            apiKey = apiKey,
            model = preferences[MODEL] ?: "gpt-4o-mini",
            responseFormat = TranslationResponseFormat.entries.firstOrNull { it.name == preferences[RESPONSE_FORMAT] }
                ?: TranslationResponseFormat.JSON_BATCH,
            sourceLanguage = preferences[SOURCE]?.takeIf { it in translationLanguages } ?: "auto",
            targetLanguage = preferences[TARGET]?.takeIf { it in translationLanguages } ?: "zh-CN",
        )
    }

    fun readingChoice(bookId: String): Flow<ReadingTranslationChoice> =
        context.translationServiceDataStore.data.map { preferences ->
            val provider = TranslationProviderKind.entries.firstOrNull {
                it.name == (preferences[comicLanguageKey(bookId, "provider")] ?: preferences[PROVIDER])
            } ?: TranslationProviderKind.OPENAI_COMPATIBLE
            val source = preferences[comicLanguageKey(bookId, "source")] ?: preferences[SOURCE] ?: "auto"
            val target = preferences[comicLanguageKey(bookId, "target")] ?: preferences[TARGET] ?: "zh-CN"
            ReadingTranslationChoice(
                provider,
                source.takeIf { it == "auto" || it in translationLanguages } ?: "auto",
                target.takeIf { it in translationLanguages } ?: "zh-CN",
            )
        }.distinctUntilChanged()

    suspend fun selectReadingChoice(bookId: String, choice: ReadingTranslationChoice) {
        require(choice.source == "auto" || choice.source in translationLanguages)
        require(choice.target in translationLanguages)
        context.translationServiceDataStore.edit {
            it[comicLanguageKey(bookId, "provider")] = choice.provider.name
            it[comicLanguageKey(bookId, "source")] = choice.source
            it[comicLanguageKey(bookId, "target")] = choice.target
        }
    }

    private fun comicLanguageKey(bookId: String, role: String) = stringPreferencesKey("comic_language:$role:$bookId")

    suspend fun selectProvider(provider: TranslationProviderKind) {
        context.translationServiceDataStore.edit { it[PROVIDER] = provider.name }
    }

    suspend fun update(value: TranslationServiceSettings) {
        context.translationServiceDataStore.edit { preferences ->
            withContext(Dispatchers.IO) {
                if (apiKeyStore.read() != value.apiKey) {
                    apiKeyStore.write(value.apiKey)
                    preferences[KEY_REVISION] = (preferences[KEY_REVISION] ?: 0L) + 1L
                }
            }
            preferences[PROVIDER] = value.provider.name
            preferences[BASE_URL] = value.baseUrl
            preferences.remove(LEGACY_API_KEY)
            preferences[MODEL] = value.model
            preferences[RESPONSE_FORMAT] = value.responseFormat.name
            preferences[SOURCE] = value.sourceLanguage
            preferences[TARGET] = value.targetLanguage
        }
    }

    private companion object {
        val PROVIDER = stringPreferencesKey("provider")
        val BASE_URL = stringPreferencesKey("base_url")
        val LEGACY_API_KEY = stringPreferencesKey("api_key")
        val KEY_REVISION = longPreferencesKey("key_revision")
        val MODEL = stringPreferencesKey("model")
        val RESPONSE_FORMAT = stringPreferencesKey("response_format")
        val SOURCE = stringPreferencesKey("source_language")
        val TARGET = stringPreferencesKey("target_language")
    }
}
