package io.shenread.feature.reader.media

import androidx.lifecycle.viewModelScope
import io.mockk.*
import io.shenread.core.data.repository.MediaLyricsRepository
import io.shenread.core.datastore.LyricOffsetStore
import io.shenread.core.model.book.LrcParser
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class MediaLyricsViewModelTest {
    private val repository = mockk<MediaLyricsRepository>()
    private val offsets = mockk<LyricOffsetStore>()
    private lateinit var viewModel: MediaLyricsViewModel
    private val first = MediaLyricsRequest("source-a", "https://example.org/chapter/1", "[00:01]歌词", emptyMap())
    private val lyrics = LrcParser.parse(first.value)

    @Before fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        viewModel = MediaLyricsViewModel(repository, offsets)
        coEvery { repository.load(any(), any(), any()) } returns lyrics
        coEvery { offsets.read(any()) } returns 0L
        coEvery { offsets.save(any(), any()) } just Runs
    }

    @After fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun changingSourceCancelsOldLoadAndRestoresIndependentOffset() = runTest {
        val next = first.copy(sourceKey = "source-b")
        coEvery { repository.load(first.value, first.chapterKey, first.headers) } coAnswers {
            delay(1000)
            lyrics
        }
        coEvery { offsets.read(next.key) } returns -500L
        viewModel.load(first)
        runCurrent()
        viewModel.load(next)
        assertNull(viewModel.state.value.lyrics)
        assertTrue(viewModel.state.value.loading)
        advanceUntilIdle()
        assertEquals(next.key, viewModel.state.value.key)
        assertEquals(-500L, viewModel.state.value.delayMs)
        coVerify(exactly = 0) { offsets.read(first.key) }
    }

    @Test fun clearingChapterRemovesPreviousLyricsAndCancelsPendingResult() = runTest {
        coEvery { repository.load(any(), any(), any()) } coAnswers {
            delay(1000)
            lyrics
        }
        viewModel.load(first)
        runCurrent()
        viewModel.load(null)
        advanceUntilIdle()
        assertEquals(MediaLyricsState(), viewModel.state.value)
    }

    @Test fun rapidOffsetChangesPersistInOrderAndReloadLatestValue() = runTest {
        var saved = 0L
        coEvery { offsets.save(first.key, any()) } coAnswers {
            delay(100)
            saved = secondArg()
        }
        coEvery { offsets.read(first.key) } answers { saved }
        viewModel.load(first)
        advanceUntilIdle()
        viewModel.setDelay(500)
        viewModel.setDelay(1000)
        viewModel.setDelay(0)
        viewModel.load(first)
        advanceUntilIdle()
        assertEquals(0L, saved)
        assertEquals(0L, viewModel.state.value.delayMs)
        coVerifyOrder {
            offsets.save(first.key, 500)
            offsets.save(first.key, 1000)
            offsets.save(first.key, 0)
        }
    }

    @Test fun saveFailureRetainsEffectiveDelayAndExplainsPersistenceFailure() = runTest {
        coEvery { offsets.save(any(), any()) } throws IOException("disk")
        viewModel.load(first)
        advanceUntilIdle()
        viewModel.setDelay(500)
        advanceUntilIdle()
        assertEquals(500L, viewModel.state.value.delayMs)
        assertEquals(lyrics, viewModel.state.value.lyrics)
        assertNotNull(viewModel.state.value.offsetError)
    }

    @Test fun invalidLrcShowsRetryableErrorWithoutPreviousChapterText() = runTest {
        viewModel.load(first)
        advanceUntilIdle()
        coEvery { repository.load(any(), any(), any()) } throws IllegalArgumentException("invalid")
        viewModel.load(first.copy(chapterKey = "https://example.org/chapter/2"))
        advanceUntilIdle()
        assertNull(viewModel.state.value.lyrics)
        assertNotNull(viewModel.state.value.error)
    }
}
