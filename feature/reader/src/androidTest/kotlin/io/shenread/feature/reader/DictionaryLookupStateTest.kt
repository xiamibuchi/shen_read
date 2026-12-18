package io.shenread.feature.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class DictionaryLookupStateTest {
    @Test fun reopeningTheSameWordKeepsItsResultInsteadOfFlashingLoadingAgain() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return DictionaryPopoverViewModel(instrumentation.targetContext) as T
            }
        }
        val model = ViewModelProvider.create(store, factory)[DictionaryPopoverViewModel::class]
        try {
            instrumentation.runOnMainSync { model.lookup("book") }
            val loaded = withTimeout(10_000) { model.state.first { it.entries != null } }
            assertTrue(loaded.entries.orEmpty().isNotEmpty())
            repeat(3) {
                instrumentation.runOnMainSync {
                    model.lookup("book")
                    assertSame(loaded, model.state.value)
                }
            }
            instrumentation.runOnMainSync { model.lookup("争胜") }
            val changed = withTimeout(10_000) {
                model.state.first { it.word == "争胜" && it.entries != null }
            }
            assertTrue(changed.entries.orEmpty().any { it.headword == "争胜" })
            assertNotSame(loaded, changed)
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }
}
