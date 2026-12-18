package io.shenread.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.data.translation.ReadingTranslationChoice
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.translation.TranslationProviderKind
import io.shenread.core.model.translation.translationLanguages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

val LocalReaderTranslationService = staticCompositionLocalOf<(() -> Unit)?> { null }

internal val TranslationProviderKind.readerLabel: String
    get() = when (this) {
        TranslationProviderKind.GOOGLE -> "Google 翻译"
        TranslationProviderKind.OPENAI_COMPATIBLE -> "OpenAI 兼容"
    }

private val READER_PROVIDERS = listOf(
    TranslationProviderKind.GOOGLE,
    TranslationProviderKind.OPENAI_COMPATIBLE,
).associateWith { it.readerLabel }

internal fun ReadingTranslationChoice.readerLabel(): String =
    "${provider.readerLabel} · ${translationLanguages[source] ?: "自动检测"} → " +
        (translationLanguages[target] ?: target)

@Composable
internal fun rememberReadingTranslationChoice(bookId: String): ReadingTranslationChoice? {
    val model: ReaderTranslationSettingsViewModel = hiltViewModel()
    return remember(model, bookId) { model.choices(bookId) }.collectAsStateWithLifecycle(initialValue = null).value
}

@Composable
@Suppress("TooGenericExceptionCaught", "LongParameterList")
@OptIn(ExperimentalMaterial3Api::class)
internal fun ReaderTranslationSettingsSheet(
    title: String,
    bookId: String,
    initial: ReadingTranslationChoice,
    onDismiss: () -> Unit,
    onApply: suspend (ReadingTranslationChoice) -> Unit = {},
    validateChoice: Boolean = true,
    canApply: (ReadingTranslationChoice) -> Boolean = { true },
    onServiceSettings: (() -> Unit)? = null,
    header: (@Composable () -> Unit)? = null,
    advanced: (@Composable (ReadingTranslationChoice) -> Unit)? = null,
    model: ReaderTranslationSettingsViewModel = hiltViewModel(),
) {
    var choice by remember(bookId) { mutableStateOf(initial) }
    var applying by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    EdgeToEdgeSheet(onDismissRequest = { if (!applying) onDismiss() }) {
        Column(
            Modifier.align(Alignment.CenterHorizontally).widthIn(max = 560.dp).fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 4.dp))
            Text(
                "服务和语言只对本书生效",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                header?.invoke()
                TranslationProviderSettings(choice.provider, onServiceSettings) {
                    error = null
                    choice = choice.copy(provider = it)
                }
                TranslationLanguageSettings(choice) {
                    error = null
                    choice = it
                }
                advanced?.invoke(choice)
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss, enabled = !applying) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                Button(
                    enabled = !applying && (!validateChoice || canApply(choice)),
                    onClick = {
                        applying = true
                        scope.launch {
                            try {
                                model.apply(bookId, choice, validateChoice)
                                onApply(choice)
                                onDismiss()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                error = failure.message ?: "无法应用翻译设置，请重试"
                            } finally {
                                applying = false
                            }
                        }
                    },
                ) { Text(if (applying) "应用中…" else "应用") }
            }
        }
    }
}

@Composable
private fun TranslationProviderSettings(
    provider: TranslationProviderKind,
    openSettings: (() -> Unit)?,
    select: (TranslationProviderKind) -> Unit,
) {
    TranslationSection("翻译服务") {
        TranslationSettingPicker("服务", provider, READER_PROVIDERS, "reading-translation-provider", select)
        if (openSettings != null && provider != TranslationProviderKind.GOOGLE) {
            TextButton(onClick = openSettings) {
                Text("配置接口")
            }
        }
    }
}

@Composable
private fun TranslationLanguageSettings(
    choice: ReadingTranslationChoice,
    onChange: (ReadingTranslationChoice) -> Unit,
) {
    val targets = translationLanguages
    val sources = mapOf("auto" to "自动检测") + targets
    TranslationSection("语言") {
        TranslationSettingPicker("原文", choice.source, sources, "reader-translation-language-原文") {
            onChange(choice.copy(source = it))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        TranslationSettingPicker("译文", choice.target, targets, "reader-translation-language-译文") {
            onChange(choice.copy(target = it))
        }
    }
}

@Composable
internal fun TranslationSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
internal fun <T> TranslationSettingPicker(
    label: String,
    value: T,
    values: Map<T, String>,
    tag: String,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag).clickable { expanded = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(
                values[value] ?: "请选择",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text("  ›", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            values.forEach { (key, name) ->
                ShenDropdownMenuItem(text = { Text(name) }, onClick = {
                    expanded = false
                    onSelect(key)
                })
            }
        }
    }
}
