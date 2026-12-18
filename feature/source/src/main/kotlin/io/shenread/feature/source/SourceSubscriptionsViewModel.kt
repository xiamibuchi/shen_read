package io.shenread.feature.source

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.data.repository.SourceSubscriptionRepository
import io.shenread.core.model.source.SourceSubscriptionAutoSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Automatic-update preferences do not share the source editor/import queue's operation state. */
@HiltViewModel
class SourceSubscriptionsViewModel @Inject constructor(private val subscriptions: SourceSubscriptionRepository) :
    ViewModel() {
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    private val mutableError = MutableStateFlow<String?>(null)
    val error = mutableError.asStateFlow()
    val settings = subscriptions.autoSettings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        SourceSubscriptionAutoSettings(),
    )

    fun save(settings: SourceSubscriptionAutoSettings) = perform { subscriptions.saveAutoSettings(settings) }
    fun setEnabled(url: String, enabled: Boolean) = perform { subscriptions.setAutoEnabled(url, enabled) }

    @Suppress("TooGenericExceptionCaught") // UI boundary for persistence failures; cancellation must still propagate.
    private fun perform(action: suspend () -> Unit) {
        if (mutableBusy.value) return
        mutableBusy.value = true
        mutableError.value = null
        viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableError.value = error.message ?: "自动更新设置保存失败，请重试"
            } finally {
                mutableBusy.value = false
            }
        }
    }
}
