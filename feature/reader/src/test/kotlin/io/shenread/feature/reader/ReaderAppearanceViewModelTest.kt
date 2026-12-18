package io.shenread.feature.reader

import android.content.Context
import androidx.lifecycle.viewModelScope
import io.mockk.mockk
import io.shenread.core.data.repository.*
import io.shenread.core.model.settings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderAppearanceViewModelTest {
    private class Repository : ReaderSettingsRepository {
        override val settings = MutableStateFlow(ReaderSettings())
        var failure: Exception? = null
        override suspend fun update(settings: ReaderSettings) {
            failure?.let { throw it }
            this.settings.value = settings
        }
    }
    private val repository = Repository()
    private lateinit var model: ReaderAppearanceViewModel

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
        model = ReaderAppearanceViewModel(repository, mockk<ReaderAppearanceAssets>(), mockk<Context>())
    }

    @After fun cleanup() {
        model.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun displayEditsMergeAndDefaultsRestoreThemGlobally() = runTest {
        val original = repository.settings.value
        model.update(original, original.copy(showChapterName = false, showTimeBattery = true))
        model.update(original, original.copy(eyeComfort = true, screenTimeout = ReaderScreenTimeout.FIVE_MINUTES))
        model.update(original, original.copy(followSystemBrightness = false, brightness = .3f))
        advanceUntilIdle()
        val edited = repository.settings.value
        assertFalse(edited.showChapterName)
        assertTrue(edited.showTimeBattery)
        assertTrue(edited.eyeComfort)
        assertEquals(ReaderScreenTimeout.FIVE_MINUTES, edited.screenTimeout)
        assertFalse(edited.followSystemBrightness)
        assertEquals(.3f, edited.brightness, 0f)
        model.restoreDefaults()
        advanceUntilIdle()
        assertTrue(repository.settings.value.showChapterName)
        assertTrue(repository.settings.value.showTimeBattery)
        assertTrue(repository.settings.value.followSystemBrightness)
    }

    @Test fun choosingDisplayedTabletDefaultPersistsThatValueRatherThanThePhoneFallback() = runTest {
        val displayed = ReaderSettings(textSizeSp = 22f)
        model.update(displayed, displayed.copy(useDefaultTextSize = false))
        advanceUntilIdle()
        assertEquals(22f, repository.settings.value.textSizeSp, 0f)
        assertFalse(repository.settings.value.useDefaultTextSize)
    }

    @Test fun queuedEditsMergeOnlyChangedFieldsAndDayNightReturnsToTheSelectedBackground() = runTest {
        val base = ReaderSettings(background = ReaderBackgroundPresets.green)
        repository.settings.value = base
        model.update(base, base.copy(textSizeSp = 24f))
        model.update(base, base.copy(lineSpacingMultiplier = 1.9f))
        model.toggleDayNight()
        model.toggleDayNight()
        advanceUntilIdle()
        assertEquals(base.copy(textSizeSp = 24f, lineSpacingMultiplier = 1.9f), repository.settings.value)
    }

    @Test fun selectingBackgroundExitsNightModeWhileKeepingTypography() = runTest {
        val original = ReaderSettings(textSizeSp = 24f, background = ReaderBackgroundPresets.white, nightMode = true)
        repository.settings.value = original
        model.update(original, original.copy(background = ReaderBackgroundPresets.xuan))
        advanceUntilIdle()
        assertEquals(24f, repository.settings.value.textSizeSp, 0f)
        assertFalse(repository.settings.value.nightMode)
        assertEquals(ReaderBackgroundPresets.xuan, repository.settings.value.background)
    }

    @Test fun failedWriteKeepsCurrentSettingsAndCanBeRetried() = runTest {
        val initial = repository.settings.value
        repository.failure = IOException("存储已满")
        model.update(initial, initial.copy(textSizeSp = 24f))
        advanceUntilIdle()
        assertEquals(initial, repository.settings.value)
        assertEquals("存储已满", model.error.value)
        assertFalse(model.busy.value)
        repository.failure = null
        model.update(initial, initial.copy(textSizeSp = 24f))
        advanceUntilIdle()
        assertNull(model.error.value)
        assertEquals(24f, repository.settings.value.textSizeSp, 0f)
    }
}
