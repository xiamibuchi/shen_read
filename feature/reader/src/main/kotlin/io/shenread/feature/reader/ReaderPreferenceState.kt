package io.shenread.feature.reader

import io.shenread.core.data.repository.ReaderSettingsRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*

private const val SETTINGS_SUBSCRIPTION_TIMEOUT_MS = 5000L

/** A fallback default is not a displayed user preference, especially for initial scroll restoration. */
internal class ReaderPreferenceState(scope: CoroutineScope, repository: ReaderSettingsRepository, bookId: BookId) {
    private val resolvedState = MutableStateFlow(false)
    val resolved = resolvedState.asStateFlow()
    val settings = repository.settingsFor(bookId)
        .onEach { resolvedState.value = true }
        .stateIn(scope, SharingStarted.WhileSubscribed(SETTINGS_SUBSCRIPTION_TIMEOUT_MS), ReaderSettings())
}
