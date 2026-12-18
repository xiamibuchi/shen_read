package io.shenread.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.datastore.AppearanceSettingsStore
import io.shenread.core.model.settings.AppAppearance
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class AppearanceViewModel @Inject constructor(store: AppearanceSettingsStore) : ViewModel() {
    val dynamicColor = store.dynamicColor.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val settings = store.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppAppearance())
}
