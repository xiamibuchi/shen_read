package io.shenread.feature.explore

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourcePurpose
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.datastore.ExploreFavorite
import io.shenread.core.datastore.ExploreFavoritesStore
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.ExploreKind
import io.shenread.core.model.source.ExploreKinds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

/** Observe source metadata; only load the source explicitly expanded by the user. */
@HiltViewModel
class ExploreViewModel @Inject constructor(
    private val repository: BookSourceRepository,
    private val parser: SourceParser,
    private val savedState: SavedStateHandle,
    @IoDispatcher private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val privacy: PrivacyRepository,
    private val favoritesStore: ExploreFavoritesStore? = null,
) : ViewModel() {
    private val _uiState = MutableStateFlow<ExploreUiState>(ExploreUiState.Loading)
    val uiState = _uiState.asStateFlow()
    val privacySettings = privacy.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val privateSources = privacy.privateSources.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    val privacyUnlocked = privacy.unlocked
    val favorites = (favoritesStore?.favorites ?: flowOf(emptyList()))
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    private var observeJob: Job? = null
    private var categoryJob: Job? = null
    private var actionJob: Job? = null
    private var saveValuesJob: Job? = null
    private var active = true
    private var resumeCategories = false

    init {
        load()
    }

    fun load() {
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            repository.observeVisible().flowOn(dispatcher).catch { error ->
                if (error is CancellationException) throw error
                _uiState.value = ExploreUiState.Failed(error.message ?: "书源读取失败，请重试")
            }.collect(::updateSources)
        }
    }

    private fun updateSources(all: List<BookSource>) {
        val sources = all.filter { it.enabled && it.enabledExplore && !it.exploreUrl.isNullOrBlank() }
        val previous = ready()
        val expanded = previous?.expandedSource ?: savedState.get<String>(EXPANDED)
        val source = sources.firstOrNull { it.url == expanded }
        if (source == null) {
            categoryJob?.cancel()
            actionJob?.cancel()
            saveValuesJob?.cancel()
            savedState[EXPANDED] = null
            resumeCategories = false
        }
        if (sources.isEmpty()) {
            _uiState.value = ExploreUiState.NoSource
            return
        }
        val keep = previous != null && source != null && previous.source == source
        _uiState.value = if (keep) {
            previous.copy(sources = sources)
        } else {
            ExploreUiState.Ready(sources = sources, expandedSource = source?.url)
        }
        if (source != null && (!keep || resumeCategories)) {
            resumeCategories = !active
            if (active) loadKinds(source, false)
        }
    }

    fun selectSource(source: BookSource) {
        val state = ready() ?: return
        if (source !in state.sources) return
        categoryJob?.cancel()
        actionJob?.cancel()
        val expanded = source.url.takeUnless { state.expandedSource == it }
        savedState[EXPANDED] = expanded
        _uiState.value =
            state.copy(
                expandedSource = expanded,
                kinds = ExploreKinds(),
                error = null,
                isLoading = false,
                actionRunning = false,
            )
        if (expanded != null) loadKinds(source, false)
    }

    fun refresh() {
        val source = ready()?.source
        if (source == null) load() else loadKinds(source, true)
    }

    fun disableSource(source: BookSource, discoveryOnly: Boolean) = manageSource {
        if (discoveryOnly) {
            repository.setExploreEnabled(setOf(source.url), false)
        } else {
            repository.setEnabled(source.url, false)
        }
    }

    fun setSourcePrivate(source: BookSource, private: Boolean) = manageSource {
        privacy.setSourcePrivate(source.url, private)
    }

    fun lockPrivateContent() = manageSource { privacy.lock() }

    fun removeFavorite(favorite: ExploreFavorite) = manageSource {
        favoritesStore?.setFavorite(favorite, false)
    }

    suspend fun unlockPrivateContent(password: String): Boolean {
        if (!privacy.verifyPassword(password)) return false
        privacy.unlock()
        return true
    }

    fun unlockPrivateContentWithBiometric() = manageSource { privacy.unlock() }

    fun consumeMessage() {
        _message.value = null
    }

    @Suppress("TooGenericExceptionCaught")
    private fun manageSource(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _message.value = error.message ?: "书源设置保存失败，请重试"
            }
        }
    }

    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        if (!value) {
            resumeCategories = ready()?.isLoading == true
            categoryJob?.cancel()
            actionJob?.cancel()
            ready()?.let { _uiState.value = it.copy(isLoading = false, actionRunning = false) }
        } else {
            if (resumeCategories) ready()?.source?.let { loadKinds(it, false) }
            resumeCategories = false
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun changeValue(kind: ExploreKind, value: String) {
        val state = ready() ?: return
        val source = state.source ?: return
        val values = state.kinds.values + (kind.title to value)
        _uiState.value = state.copy(kinds = state.kinds.copy(values = values))
        saveValuesJob?.cancel()
        saveValuesJob = viewModelScope.launch {
            try {
                withContext(dispatcher) {
                    parser.storeExploreValues(repository.resolveSource(source, BookSourcePurpose.EXPLORE), values)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                update(source) { it.copy(error = error.message ?: "分类选项保存失败，请重试") }
            }
        }
        execute(kind, value, debounce = kind.type == "text")
    }

    fun runAction(kind: ExploreKind) {
        execute(kind, null, false)
    }

    fun openKind(kind: ExploreKind, onOpen: (BookSource, ExploreKind) -> Unit) {
        if (kind.isLink) execute(kind.copy(action = null), null, false) { source -> onOpen(source, kind) }
    }

    @Suppress("TooGenericExceptionCaught") // A third-party script error is a recoverable page error.
    private fun loadKinds(source: BookSource, refresh: Boolean) {
        categoryJob?.cancel()
        actionJob?.cancel()
        ready()?.let { _uiState.value = it.copy(isLoading = true, error = null, actionRunning = false) }
        categoryJob = viewModelScope.launch {
            try {
                val kinds = withTimeout(TIMEOUT_MS) {
                    withContext(dispatcher) {
                        parser.exploreKinds(repository.resolveSource(source, BookSourcePurpose.EXPLORE), refresh)
                    }
                }
                currentCoroutineContext().ensureActive()
                update(source) { it.copy(kinds = kinds, isLoading = false, error = null) }
            } catch (error: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                update(source) { it.copy(isLoading = false, error = "分类加载超时，请重试或选择其他书源") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                update(source) { it.copy(isLoading = false, error = error.message ?: "分类加载失败，请重试") }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun execute(
        kind: ExploreKind,
        value: String?,
        debounce: Boolean,
        onComplete: ((BookSource) -> Unit)? = null,
    ) {
        val source = ready()?.source ?: return
        actionJob?.cancel()
        actionJob = viewModelScope.launch {
            if (debounce) delay(INPUT_DEBOUNCE_MS)
            update(source) { it.copy(actionRunning = true, error = null) }
            try {
                val values = ready()?.kinds?.values.orEmpty()
                val result = withTimeout(TIMEOUT_MS) {
                    withContext(dispatcher) {
                        val rules = repository.resolveSource(source, BookSourcePurpose.EXPLORE)
                        parser.exploreAction(rules, kind, value, values)
                    }
                }
                currentCoroutineContext().ensureActive()
                update(source) { it.copy(kinds = result, actionRunning = false) }
                if (active && ready()?.expandedSource == source.url) onComplete?.invoke(source)
            } catch (error: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                update(source) { it.copy(actionRunning = false, error = "书源操作超时，请重试") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                update(source) { it.copy(actionRunning = false, error = error.message ?: "书源操作失败，请重试") }
            }
        }
    }

    private fun ready() = _uiState.value as? ExploreUiState.Ready
    private fun update(source: BookSource, transform: (ExploreUiState.Ready) -> ExploreUiState.Ready) {
        val state = ready() ?: return
        if (active && state.expandedSource == source.url) _uiState.value = transform(state)
    }

    private companion object {
        const val EXPANDED = "explore-expanded-source"
        const val TIMEOUT_MS = 30_000L
        const val INPUT_DEBOUNCE_MS = 600L
    }
}
