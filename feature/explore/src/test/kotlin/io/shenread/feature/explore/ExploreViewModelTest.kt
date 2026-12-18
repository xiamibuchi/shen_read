package io.shenread.feature.explore

import androidx.lifecycle.SavedStateHandle
import io.mockk.*
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.source.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ExploreViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val repository = mockk<BookSourceRepository>()
    private val parser = mockk<SourceParser>()
    private val first = BookSource("https://first.example", "一", exploreUrl = "@js:dynamic()")
    private val second = first.copy(url = "https://second.example", name = "二")
    private val sources = MutableStateFlow(listOf(first, second))
    private val definitions = ExploreKinds(listOf(ExploreKind("全部", "/all"), ExploreKind("关键词", type = "text")))

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        every { repository.observeVisible() } returns sources
        coEvery { repository.resolveSource(any(), any()) } coAnswers { firstArg() }
        coEvery { parser.exploreKinds(any(), any()) } returns definitions
        coEvery { parser.exploreAction(any(), any(), any(), any()) } returns definitions
        coEvery { parser.storeExploreValues(any(), any()) } just Runs
    }

    @After fun cleanup() {
        Dispatchers.resetMain()
    }

    @Test fun homepageIncludesDynamicSourcesButDoesNotFetchUntilExpanded() = runTest(dispatcher) {
        val model = model()
        runCurrent()
        assertEquals(2, ready(model).sources.size)
        coVerify(exactly = 0) { parser.exploreKinds(any(), any()) }
        model.selectSource(first)
        runCurrent()
        assertEquals(definitions, ready(model).kinds)
        model.selectSource(first)
        assertNull(ready(model).expandedSource)
        model.setActive(false)
    }

    @Test fun aFailedSourceDoesNotBlockOtherSourcesAndCanBeRefreshed() = runTest(dispatcher) {
        coEvery { parser.exploreKinds(first, any()) } throws IOException("网络连接失败")
        val model = model()
        runCurrent()
        model.selectSource(first)
        runCurrent()
        assertEquals("网络连接失败", ready(model).error)
        model.selectSource(second)
        runCurrent()
        assertNull(ready(model).error)
        model.refresh()
        runCurrent()
        coVerify { parser.exploreKinds(second, true) }
        model.setActive(false)
    }

    @Test fun lateFailureFromCancelledSourceCannotReplaceTheCurrentSource() = runTest(dispatcher) {
        coEvery { parser.exploreKinds(first, any()) } coAnswers {
            withContext(NonCancellable) {
                delay(1000)
                throw IOException("旧源失败")
            }
        }
        val model = model()
        runCurrent()
        model.selectSource(first)
        runCurrent()
        model.selectSource(second)
        advanceTimeBy(1001)
        runCurrent()
        assertEquals(second, ready(model).source)
        assertNull(ready(model).error)
        assertFalse(ready(model).isLoading)
        model.setActive(false)
    }

    @Test fun sourceEditsReloadCategoriesAndRemovingASourceClosesIt() = runTest(dispatcher) {
        val model = model()
        runCurrent()
        model.selectSource(first)
        runCurrent()
        val changed = first.copy(exploreUrl = "新分类::/new")
        sources.value = listOf(changed, second)
        runCurrent()
        coVerify { parser.exploreKinds(changed, false) }
        sources.value = listOf(second)
        runCurrent()
        assertNull(ready(model).expandedSource)
        model.setActive(false)
    }

    @Test fun textIsSavedImmediatelyAndOpeningALinkFlushesTheLatestValues() = runTest(dispatcher) {
        val model = model()
        runCurrent()
        model.selectSource(first)
        runCurrent()
        val input = definitions.items[1]
        model.changeValue(input, "剑来")
        runCurrent()
        coVerify { parser.storeExploreValues(first, mapOf("关键词" to "剑来")) }
        coVerify(exactly = 0) { parser.exploreAction(any(), input, any(), any()) }
        var opened = false
        model.openKind(definitions.items[0]) { _, _ -> opened = true }
        runCurrent()
        assertTrue(opened)
        coVerify { parser.exploreAction(first, definitions.items[0], null, mapOf("关键词" to "剑来")) }
        model.setActive(false)
    }

    @Test fun returningFromBookListKeepsTheExpandedSourceWithoutRepeatingItsRequest() = runTest(dispatcher) {
        val model = model()
        runCurrent()
        model.selectSource(first)
        runCurrent()
        model.setActive(false)
        model.setActive(true)
        runCurrent()
        assertEquals(first, ready(model).source)
        coVerify(exactly = 1) { parser.exploreKinds(first, false) }
        model.setActive(false)
    }

    @Test fun discoveryDisabledSourcesAreExcluded() = runTest(dispatcher) {
        sources.value = listOf(first.copy(enabledExplore = false), second)
        val model = model()
        runCurrent()
        assertEquals(listOf(second), ready(model).sources)
        model.setActive(false)
    }

    private fun model() = ExploreViewModel(
        repository,
        parser,
        SavedStateHandle(),
        dispatcher,
        mockk<PrivacyRepository> {
            every { settings } returns flowOf(io.shenread.core.model.privacy.PrivacySettings())
            every { privateSources } returns flowOf(emptySet())
            every { unlocked } returns MutableStateFlow(false)
        },
    )
    private fun ready(model: ExploreViewModel) = model.uiState.value as ExploreUiState.Ready
}
