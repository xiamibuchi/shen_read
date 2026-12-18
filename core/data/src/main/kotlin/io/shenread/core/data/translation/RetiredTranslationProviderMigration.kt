package io.shenread.core.data.translation

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import io.shenread.core.model.translation.TranslationProviderKind
import java.io.File

/** Remove retired translation model files and migrate old provider selections. */
internal class RetiredTranslationProviderMigration(noBackupFiles: File) : DataMigration<Preferences> {
    private val modelDirectory = File(noBackupFiles, "sakura")
    private val retiredDirectories = listOf(
        File(noBackupFiles, "comic-models"),
        File(noBackupFiles, "com.google.mlkit.translate.models"),
        File(noBackupFiles, "com.google.firebase.ml.translate.models"),
    )
    private val retiredFiles = listOf(
        File(modelDirectory, "sakura-1.5b-qwen2.5-v1.0-Q5KS.gguf"),
        File(modelDirectory, "import.part"),
    )

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[PROVIDER] in RETIRED_PROVIDERS || retiredBookProviders(currentData).isNotEmpty() ||
            retiredFiles.any(File::isFile) ||
            retiredDirectories.any(File::isDirectory)

    override suspend fun migrate(currentData: Preferences): Preferences {
        val provider = when (currentData[PROVIDER]) {
            RETIRED_YOUDAO -> TranslationProviderKind.GOOGLE
            in RETIRED_PROVIDERS -> TranslationProviderKind.OPENAI_COMPATIBLE
            else -> null
        }
        val bookProviders = retiredBookProviders(currentData)
        if (provider == null && bookProviders.isEmpty()) return currentData
        return currentData.toMutablePreferences().apply {
            if (provider != null) this[PROVIDER] = provider.name
            bookProviders.forEach { remove(stringPreferencesKey(it.name)) }
        }
    }

    private fun retiredBookProviders(data: Preferences) = data.asMap().filter { (key, value) ->
        key.name.startsWith(BOOK_PROVIDER_PREFIX) && value == RETIRED_YOUDAO
    }.keys

    override suspend fun cleanUp() {
        retiredFiles.filter(File::isFile).forEach { it.delete() }
        modelDirectory.delete() // Only succeeds if no other files are present.
        retiredDirectories.filter(File::isDirectory).forEach { it.deleteRecursively() }
    }

    private companion object {
        const val RETIRED_YOUDAO = "YOUDAO_WEB"
        const val BOOK_PROVIDER_PREFIX = "comic_language:provider:"
        val RETIRED_PROVIDERS = setOf("SAKURA_LOCAL", "ML_KIT_OFFLINE", RETIRED_YOUDAO)
        val PROVIDER = stringPreferencesKey("provider")
    }
}
