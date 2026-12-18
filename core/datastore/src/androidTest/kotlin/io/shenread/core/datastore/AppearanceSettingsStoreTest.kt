package io.shenread.core.datastore

import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.settings.AppDarkMode
import io.shenread.core.model.settings.AppTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceSettingsStoreTest {
    @Test
    fun dynamicColorChoiceIsSharedAcrossStoreInstances() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = AppearanceSettingsStore(context)
        val previous = first.settings.first()
        try {
            first.setDynamicColor(false)
            assertFalse(AppearanceSettingsStore(context).dynamicColor.first())
            first.setDynamicColor(true)
            assertTrue(AppearanceSettingsStore(context).dynamicColor.first())
        } finally {
            first.setTheme(previous.theme)
            first.setDarkMode(previous.darkMode)
        }
    }

    @Test
    fun themeAndDarkModeAreSavedIndependently() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = AppearanceSettingsStore(context)
        val previous = first.settings.first()
        try {
            first.setTheme(AppTheme.BLUE)
            first.setDarkMode(AppDarkMode.DARK)
            val restored = AppearanceSettingsStore(context).settings.first()
            assertEquals(AppTheme.BLUE, restored.theme)
            assertEquals(AppDarkMode.DARK, restored.darkMode)
            first.setTheme(AppTheme.ROSE)
            assertEquals(AppDarkMode.DARK, first.settings.first().darkMode)
        } finally {
            first.setTheme(previous.theme)
            first.setDarkMode(previous.darkMode)
        }
    }
}
