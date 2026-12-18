package io.shenread.feature.source

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceManagementStateTest {
    @Test fun selectedSourcesAndQueryRestoreBeforeTheFirstRepositoryEmission() {
        val saved = SavedStateHandle()
        val before = SourceManagementState(saved)
        before.setQuery("书源验收")
        before.enter(setOf("https://source.test/a", "https://source.test/b"))
        val restored = SourceManagementState(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        assertTrue(restored.selecting.value)
        assertEquals("书源验收", restored.query.value)
        assertEquals(setOf("https://source.test/a", "https://source.test/b"), restored.selected.value.toSet())
        restored.reconcileAvailable(setOf("https://source.test/a", "https://source.test/b", "https://source.test/c"))
        assertEquals(2, restored.selected.value.size)
    }

    @Test fun repositoryDeletionPrunesOnlyMissingUrlsAndExplicitExitClearsSelection() {
        val state = SourceManagementState(SavedStateHandle())
        state.enter(setOf("group-a", "group-b"))
        state.reconcileAvailable(setOf("group-a", "group-b", "group-c"))
        state.toggle("group-c")
        state.reconcileAvailable(setOf("group-a", "group-c"))
        assertEquals(setOf("group-a", "group-c"), state.selected.value.toSet())
        assertTrue(state.selecting.value)
        state.exit()
        assertFalse(state.selecting.value)
        assertEquals(emptyList<String>(), state.selected.value)
    }
}
