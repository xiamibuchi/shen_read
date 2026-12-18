package io.shenread.feature.reader

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.data.translation.TextTranslationService
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.translation.translationLanguages
import io.shenread.core.ui.component.ReaderTranslationServiceDialog
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

@HiltViewModel
internal class ReaderSelectionTranslationViewModel @Inject constructor(private val service: TextTranslationService) :
    ViewModel() {
    suspend fun translate(text: String, useGoogle: Boolean): SelectionTranslation {
        if (useGoogle) service.useGoogle()
        val settings = service.configuration()
        if (settings.needsProviderSetup) return SelectionTranslation.Setup
        val language = translationLanguages[settings.targetLanguage] ?: settings.targetLanguage
        return SelectionTranslation.Done(
            service.translateSelection(text, settings),
            language,
        )
    }
}

internal sealed interface SelectionTranslation {
    data object Loading : SelectionTranslation
    data object Setup : SelectionTranslation
    data class Done(val text: String, val language: String) : SelectionTranslation
    data object Failed : SelectionTranslation
}

@Composable
internal fun ReaderSelectionTranslation(text: String, dismiss: () -> Unit) {
    val model: ReaderSelectionTranslationViewModel = hiltViewModel()
    ReaderSelectionTranslationDialog(text, model::translate, dismiss)
}

@Suppress("TooGenericExceptionCaught")
@Composable
internal fun ReaderSelectionTranslationDialog(
    text: String,
    translate: suspend (String, Boolean) -> SelectionTranslation,
    dismiss: () -> Unit,
) {
    val openSettings = LocalReaderTranslationService.current
    val context = LocalContext.current
    var state by remember(text) { mutableStateOf<SelectionTranslation>(SelectionTranslation.Loading) }
    var attempt by remember(text) { mutableIntStateOf(0) }
    var useGoogle by remember(text) { mutableStateOf(false) }
    LaunchedEffect(text, attempt) {
        state = SelectionTranslation.Loading
        val selectGoogle = useGoogle
        useGoogle = false
        state = try {
            translate(text, selectGoogle)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            SelectionTranslation.Failed
        }
    }
    val current = state
    if (current == SelectionTranslation.Setup) {
        ReaderTranslationServiceDialog(
            useGoogle = {
                useGoogle = true
                attempt++
            },
            openSettings = openSettings?.let {
                {
                    dismiss()
                    it()
                }
            },
            dismiss = dismiss,
            description = "Google 翻译无需 API Key。只会发送你选中的文字。",
        )
        return
    }
    ShenDialog(
        modifier = Modifier.testTag("reader-selection-translation"),
        onDismissRequest = dismiss,
        title = { Text(if (current is SelectionTranslation.Done) "译文 · ${current.language}" else "翻译选文") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) }
                when (current) {
                    SelectionTranslation.Loading -> Text("正在翻译…")

                    SelectionTranslation.Failed -> Text(
                        "翻译失败，请检查网络或翻译服务设置后重试。",
                        color = MaterialTheme.colorScheme.error,
                    )

                    is SelectionTranslation.Done -> {
                        SelectionContainer { Text(current.text) }
                    }

                    SelectionTranslation.Setup -> Unit
                }
            }
        },
        confirmButton = {
            when (current) {
                is SelectionTranslation.Done -> TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("译文", current.text))
                }) { Text("复制译文") }

                SelectionTranslation.Failed ->
                    TextButton(onClick = { attempt++ }) { Text("重试") }

                else -> Unit
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("关闭") } },
    )
}
