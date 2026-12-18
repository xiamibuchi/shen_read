package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.ProgressSyncRepository
import io.shenread.core.designsystem.component.Card
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.*
import io.shenread.core.ui.component.ProgressSyncChoices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ReaderProgressSyncViewModel @Inject constructor(
    state: SavedStateHandle,
    private val repository: ProgressSyncRepository,
) : ViewModel() {
    private val id = BookId(checkNotNull(state.get<String>("bookId")))
    val book = repository.observeBook(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), null)
    private val busyState = MutableStateFlow(false)
    val busy = busyState.asStateFlow()
    private val errorState = MutableStateFlow<String?>(null)
    val error = errorState.asStateFlow()

    @Suppress("TooGenericExceptionCaught") // Keep the current reader usable on sync/database errors.
    fun choose(book: ProgressSyncBook, event: ProgressEvent, applied: (ReadingLocator) -> Unit) {
        if (busyState.value) return
        busyState.value = true
        viewModelScope.launch {
            errorState.value = null
            try {
                applied(repository.choose(id, event.id, book.choices.map { it.id }.toSet()))
            } catch (
                error: CancellationException,
            ) {
                throw error
            } catch (
                error: Exception,
            ) {
                errorState.value = error.message ?: "接续阅读失败，请重新查看同步位置"
            } finally {
                busyState.value = false
            }
        }
    }
}

@Composable
internal fun ReaderProgressSyncNotice(
    onBeforeChoose: () -> Unit,
    onApplied: (ReadingLocator) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ReaderProgressSyncViewModel = hiltViewModel(),
) {
    val book by viewModel.book.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    var show by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf<Set<String>>(emptySet()) }
    val current = book
    val heads = current?.choices?.map { it.id }?.toSet().orEmpty()
    if (current != null && current.needsChoice && heads != dismissed) {
        Card(modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp)) {
            Row {
                TextButton(onClick = {
                    show = true
                }) { Text(if (current.conflict) "阅读进度有冲突 · 查看" else "其他设备有新位置 · 查看") }
                TextButton(onClick = { dismissed = heads }) { Text("稍后") }
            }
        }
    }
    if (show && current != null) {
        ProgressSyncChoices(current, busy, { event ->
            onBeforeChoose()
            viewModel.choose(current, event) { locator ->
                onApplied(locator)
                show = false
            }
        }, {
            show = false
            dismissed = heads
        }, error = error)
    }
}
