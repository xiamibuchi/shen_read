package io.shenread.feature.reader

import android.content.ContextWrapper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.data.dictionary.DictionaryStore
import io.shenread.core.data.dictionary.LocalDictionary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DictionaryLookupStateTest {
    @Test fun lookupReportsThatNoDictionariesAreInstalled() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val store = ViewModelStore()
        val emptyFiles = Files.createTempDirectory(instrumentation.targetContext.cacheDir.toPath(), "lookup").toFile()
        val context = object : ContextWrapper(instrumentation.targetContext) {
            override fun getFilesDir(): File = emptyFiles
        }
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return DictionaryPopoverViewModel(LocalDictionary(DictionaryStore(context))) as T
            }
        }
        val model = ViewModelProvider.create(store, factory)[DictionaryPopoverViewModel::class]
        try {
            instrumentation.runOnMainSync { model.lookup("book") }
            val loaded = withTimeout(10_000) { model.state.first { it.result != null || it.error } }
            val result = checkNotNull(loaded.result)
            assertEquals("book", loaded.word)
            assertFalse(result.hasDictionaries)
            assertTrue(result.entries.isEmpty())
        } finally {
            instrumentation.runOnMainSync { store.clear() }
            emptyFiles.deleteRecursively()
        }
    }
}
