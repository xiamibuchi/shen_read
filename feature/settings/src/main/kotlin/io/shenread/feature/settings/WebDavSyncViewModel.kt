package io.shenread.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.ProgressSyncRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class WebDavSyncViewModel @Inject constructor(private val repository: ProgressSyncRepository) : ViewModel() {
    val settings = repository.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        ProgressSyncSettings(),
    )
    val status = repository.status.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProgressSyncStatus())
    val books = repository.books.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val working = MutableStateFlow(false)
    val busy = working.asStateFlow()
    private val errorState = MutableStateFlow<String?>(null)
    val error = errorState.asStateFlow()

    init {
        work { repository.loadSettings() }
    }
    fun save(value: ProgressSyncSettings, password: String?) = work { repository.configure(value, password) }
    fun sync() = work { repository.synchronize() }
    fun selectProvider(provider: ProgressSyncProvider) = work { repository.selectProvider(provider) }
    fun disconnect() = work { repository.disconnect() }
    fun choose(book: ProgressSyncBook, event: ProgressEvent) = work {
        repository.choose(book.bookId, event.id, book.choices.map { it.id }.toSet())
    }

    @Suppress("TooGenericExceptionCaught") // Native UI boundary; never render provider responses or credentials.
    private fun work(action: suspend () -> Unit) {
        if (working.value) return
        working.value = true
        viewModelScope.launch {
            errorState.value = null
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errorState.value =
                    if (error is IllegalArgumentException) error.message else "同步操作失败，本机进度已保留，请检查配置或稍后重试"
            } finally {
                working.value = false
            }
        }
    }
}
