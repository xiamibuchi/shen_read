package io.shenread.feature.reader

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.data.dictionary.DictionaryEntry
import io.shenread.core.data.dictionary.LocalDictionary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val DICTIONARY_LOG_TAG = "ReaderDictionary"

internal data class DictionaryPopoverState(
    val word: String = "",
    val entries: List<DictionaryEntry>? = null,
    val error: Boolean = false,
)

@HiltViewModel
internal class DictionaryPopoverViewModel @Inject constructor(@ApplicationContext context: Context) : ViewModel() {
    private val repository = LocalDictionary(context)
    private val stateValue = MutableStateFlow(DictionaryPopoverState())
    val state = stateValue.asStateFlow()
    private var lookupJob: Job? = null

    // Files and SQLite can fail independently; the popover shows one recovery state.
    @Suppress("TooGenericExceptionCaught")
    fun lookup(word: String) {
        val current = stateValue.value
        if (current.word == word && (current.entries != null || lookupJob?.isActive == true)) return
        lookupJob?.cancel()
        stateValue.value = DictionaryPopoverState(word)
        lookupJob = viewModelScope.launch {
            val trace = Log.isLoggable(DICTIONARY_LOG_TAG, Log.DEBUG)
            if (trace) Log.d(DICTIONARY_LOG_TAG, "lookup-started")
            try {
                stateValue.value = DictionaryPopoverState(word, repository.lookup(word))
                if (trace) Log.d(DICTIONARY_LOG_TAG, "lookup-completed")
            } catch (error: Exception) {
                if (error is CancellationException) {
                    if (trace) Log.d(DICTIONARY_LOG_TAG, "lookup-cancelled")
                    throw error
                }
                if (trace) Log.d(DICTIONARY_LOG_TAG, "lookup-failed ${error.javaClass.simpleName}")
                stateValue.value = DictionaryPopoverState(word, error = true)
            }
        }
    }
}
