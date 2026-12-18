package io.shenread.feature.reader

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.data.dictionary.DictionaryEntry
import io.shenread.core.designsystem.component.TextButton

internal val DictionaryPanelHeight = 320.dp
internal val LocalReaderDictionaryManagement = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Definition scrolls independently; the three actions always stay visible at the bottom. */
@Composable
internal fun DictionaryPopover(
    word: String,
    anchor: android.graphics.Rect?,
    dismiss: () -> Unit,
    searchBook: (String) -> Unit,
) {
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val center = with(density) {
        IntRect(
            configuration.screenWidthDp.dp.roundToPx() / 2,
            configuration.screenHeightDp.dp.roundToPx() / 2,
            configuration.screenWidthDp.dp.roundToPx() / 2 + 1,
            configuration.screenHeightDp.dp.roundToPx() / 2 + 1,
        )
    }
    val bounds = anchor?.let { IntRect(it.left, it.top, it.right, it.bottom) } ?: center
    androidx.activity.compose.BackHandler(onBack = dismiss)
    ReaderSelectionPanel(rememberSelectionPanelGeometry(bounds), dismiss) {
        DictionaryPanel(word, dismiss, searchBook = searchBook)
    }
}

@Composable
internal fun DictionaryPanel(
    word: String,
    dismiss: () -> Unit,
    host: @Composable (@Composable () -> Unit) -> Unit = { it() },
    onTranslate: (() -> Unit)? = null,
    searchBook: (String) -> Unit,
) {
    val context = LocalContext.current
    val manageDictionaries = LocalReaderDictionaryManagement.current
    val viewModel: DictionaryPopoverViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(word) { viewModel.lookup(word) }
    val result = state.result.takeIf { state.word == word }
    val error = state.word == word && state.error
    host {
        DictionaryPopoverContent(
            word,
            result?.entries,
            error,
            DictionaryPanelHeight,
            onBing = { openSearch(context, "www.bing.com", "/search", "q", word) },
            onBaidu = { openSearch(context, "www.baidu.com", "/s", "wd", word) },
            onBookSearch = {
                dismiss()
                searchBook(word)
            },
            onTranslate = onTranslate,
            hasDictionaries = result?.hasDictionaries != false,
            onManageDictionaries = manageDictionaries?.let { navigate ->
                {
                    dismiss()
                    navigate()
                }
            },
        )
    }
}

@Composable
internal fun DictionaryPopoverContent(
    word: String,
    entries: List<DictionaryEntry>?,
    error: Boolean,
    maxHeight: Dp,
    onBing: () -> Unit,
    onBaidu: () -> Unit,
    onBookSearch: () -> Unit,
    onTranslate: (() -> Unit)? = null,
    hasDictionaries: Boolean = true,
    onManageDictionaries: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth().height(maxHeight).testTag("dictionary-popover"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                word,
                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            onTranslate?.let { action ->
                TextButton(onClick = action, contentColor = MaterialTheme.colorScheme.primary) { Text("翻译") }
            }
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp).testTag("dictionary-definitions"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                error -> Text("本地词典读取失败", color = MaterialTheme.colorScheme.error)

                entries == null -> Text("正在查找本地词典…")

                !hasDictionaries -> {
                    Text("尚未安装离线词典")
                    onManageDictionaries?.let { action ->
                        TextButton(onClick = action, contentPadding = PaddingValues(vertical = 8.dp)) {
                            Text("词典管理", Modifier.widthIn(min = ButtonDefaults.MinWidth), textAlign = TextAlign.Start)
                        }
                    }
                }

                entries.isEmpty() -> Text("本地词典暂无“$word”的释义")

                else -> entries.forEachIndexed { entryIndex, entry ->
                    if (!entry.headword.equals(word, ignoreCase = true)) {
                        Text(entry.headword, style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        entry.dictionary,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    entry.readings.takeIf { it.isNotEmpty() }?.let {
                        Text("读音：${it.joinToString(" · ")}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    entry.senses.forEachIndexed { index, sense ->
                        val display = if (entry.dictionary == "汉英") {
                            formatDictionarySense(sense)
                        } else {
                            DictionarySenseDisplay(sense)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${index + 1}. ${display.definition}", style = MaterialTheme.typography.bodyMedium)
                            display.example?.let {
                                Text(
                                    "例：$it",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (entryIndex < entries.lastIndex) HorizontalDivider()
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            val contentColor = MaterialTheme.colorScheme.onSurface
            TextButton(onClick = onBing, modifier = Modifier.weight(1f), contentColor = contentColor) {
                Text("Bing 搜索")
            }
            TextButton(onClick = onBaidu, modifier = Modifier.weight(1f), contentColor = contentColor) { Text("百度搜索") }
            TextButton(onClick = onBookSearch, modifier = Modifier.weight(1f), contentColor = contentColor) {
                Text("文内搜索")
            }
        }
    }
}

private fun openSearch(context: Context, host: String, path: String, parameter: String, word: String) {
    val uri = Uri.Builder().scheme("https").authority(host).path(path).appendQueryParameter(parameter, word).build()
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "无法打开浏览器，请安装浏览器后重试", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, "无法打开浏览器，请检查浏览器设置", Toast.LENGTH_SHORT).show()
    }
}
