package io.shenread.feature.reader

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.data.translation.ReadingTranslationChoice
import io.shenread.core.data.translation.TextTranslationService
import javax.inject.Inject

@HiltViewModel
internal class ReaderTranslationSettingsViewModel @Inject constructor(private val service: TextTranslationService) :
    ViewModel() {
    fun choices(bookId: String) = service.readingChoice(bookId)

    suspend fun apply(bookId: String, choice: ReadingTranslationChoice, validate: Boolean) {
        if (validate) {
            val configuration = service.configurationFor(choice.provider)
            service.provider(configuration)
        }
        service.selectReadingChoice(bookId, choice)
    }
}
