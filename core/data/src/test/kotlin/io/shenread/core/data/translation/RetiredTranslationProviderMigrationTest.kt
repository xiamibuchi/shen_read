package io.shenread.core.data.translation

import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.shenread.core.model.translation.TranslationProviderKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RetiredTranslationProviderMigrationTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun retiredSelectionUsesTheOnlineConfigurationAndPreservesOtherSettings() = runTest {
        val migration = RetiredTranslationProviderMigration(temporary.root)
        val format = stringPreferencesKey("response_format")
        val old = preferencesOf(
            PROVIDER to "ML_KIT_OFFLINE",
            SOURCE to "en",
            TARGET to "ko",
            format to "PLAIN_TEXT",
        )

        assertTrue(migration.shouldMigrate(old))
        val migrated = migration.migrate(old)
        assertEquals(TranslationProviderKind.OPENAI_COMPATIBLE.name, migrated[PROVIDER])
        assertEquals("en", migrated[SOURCE])
        assertEquals("ko", migrated[TARGET])
        assertEquals("PLAIN_TEXT", migrated[format])
        assertFalse(migration.shouldMigrate(migrated))
    }

    @Test
    fun youdaoSelectionsFallBackWithoutChangingLanguagesOrOtherProviders() = runTest {
        val migration = RetiredTranslationProviderMigration(temporary.root)
        val oldBook = stringPreferencesKey("comic_language:provider:old")
        val otherBook = stringPreferencesKey("comic_language:provider:other")
        val bookSource = stringPreferencesKey("comic_language:source:old")
        val compatible = TranslationProviderKind.OPENAI_COMPATIBLE.name
        val old = preferencesOf(
            PROVIDER to "YOUDAO_WEB",
            TARGET to "en",
            oldBook to "YOUDAO_WEB",
            otherBook to compatible,
            bookSource to "zh-CN",
        )

        assertTrue(migration.shouldMigrate(old))
        val migrated = migration.migrate(old)
        assertEquals(TranslationProviderKind.GOOGLE.name, migrated[PROVIDER])
        assertNull(migrated[oldBook])
        assertEquals(compatible, migrated[otherBook])
        assertEquals("en", migrated[TARGET])
        assertEquals("zh-CN", migrated[bookSource])
        assertFalse(migration.shouldMigrate(migrated))

        val onlyBook = old.toMutablePreferences().apply { this[PROVIDER] = compatible }
        assertTrue(migration.shouldMigrate(onlyBook))
        val migratedBook = migration.migrate(onlyBook)
        assertEquals(compatible, migratedBook[PROVIDER])
        assertNull(migratedBook[oldBook])
    }

    @Test
    fun cleanupReclaimsOnlyRetiredAppCopiesWithoutChangingActiveProvider() = runTest {
        val migration = RetiredTranslationProviderMigration(temporary.root)
        val directory = temporary.newFolder("sakura")
        val model = File(directory, "sakura-1.5b-qwen2.5-v1.0-Q5KS.gguf").apply { writeText("model") }
        val partial = File(directory, "import.part").apply { writeText("partial") }
        val other = File(directory, "other.gguf").apply { writeText("another file") }
        val comic = temporary.newFolder("comic-models").resolve("recognizer.onnx").apply { writeText("model") }
        val language = temporary.newFolder("com.google.mlkit.translate.models", "ja_en")
            .resolve("model").apply { writeText("model") }
        val original = preferencesOf(PROVIDER to TranslationProviderKind.GOOGLE.name, SOURCE to "en")

        assertTrue(migration.shouldMigrate(original))
        assertEquals(original, migration.migrate(original))
        migration.cleanUp()

        assertFalse(model.exists())
        assertFalse(partial.exists())
        assertFalse(comic.exists())
        assertFalse(language.exists())
        assertTrue(other.exists())
        assertFalse(migration.shouldMigrate(original))
    }

    private companion object {
        val PROVIDER = stringPreferencesKey("provider")
        val SOURCE = stringPreferencesKey("source_language")
        val TARGET = stringPreferencesKey("target_language")
    }
}
