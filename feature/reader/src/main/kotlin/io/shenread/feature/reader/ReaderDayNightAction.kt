package io.shenread.feature.reader

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel

@Composable
internal fun rememberReaderDayNightAction(): () -> Unit {
    val model: ReaderAppearanceViewModel = hiltViewModel(key = "reader-appearance-global")
    return model::toggleDayNight
}
