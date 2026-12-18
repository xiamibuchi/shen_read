package io.shenread.feature.settings

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.data.dictionary.DictionaryOffer
import io.shenread.core.data.dictionary.DictionaryStore
import io.shenread.core.data.dictionary.InstalledDictionary
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.ui.component.SettingsFormSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

internal data class DictionarySettingsState(
    val installed: List<InstalledDictionary> = emptyList(),
    val offers: Map<String, DictionaryOffer> = emptyMap(),
    val busy: Set<String> = emptySet(),
    val message: String? = null,
)

@HiltViewModel
internal class DictionarySettingsViewModel @Inject constructor(private val store: DictionaryStore) : ViewModel() {
    private val mutableState = MutableStateFlow(DictionarySettingsState())
    val state = mutableState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() = run("catalog", "无法检查词典更新") {
        readOffers(refresh = false)
        readOffers(refresh = true)
    }

    fun download(offer: DictionaryOffer) = run(offer.id, "词典下载或安装失败") {
        val installed = store.download(offer)
        mutableState.value = mutableState.value.copy(message = "已安装${installed.name}")
    }

    fun import(uri: Uri) = run("import", "无法导入词典，请检查 .mdx 格式") {
        val installed = store.import(uri)
        mutableState.value = mutableState.value.copy(message = "已安装${installed.name}")
    }

    fun remove(id: String) = run(id, "无法移除词典") { store.remove(id) }

    private suspend fun readOffers(refresh: Boolean) {
        val offers = store.offers(refresh).groupBy { it.id }.mapValues { (_, versions) ->
            versions.maxBy { it.version }
        }
        mutableState.value = mutableState.value.copy(offers = offers)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun run(key: String, error: String, action: suspend () -> Unit) {
        if (key in mutableState.value.busy) return
        mutableState.value = mutableState.value.copy(busy = mutableState.value.busy + key, message = null)
        viewModelScope.launch {
            try {
                mutableState.value = mutableState.value.copy(installed = store.installed())
                action()
                mutableState.value = mutableState.value.copy(installed = store.installed())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = mutableState.value.copy(message = error)
            } finally {
                mutableState.value = mutableState.value.copy(busy = mutableState.value.busy - key)
            }
        }
    }
}

@Composable
internal fun DictionarySettingsSection(model: DictionarySettingsViewModel = hiltViewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::import)
    }
    SettingsFormSection("官方词典") {
        DictionaryStore.OFFICIAL.forEachIndexed { index, dictionary ->
            if (index > 0) HorizontalDivider()
            val offer = state.offers[dictionary.id]
            OfficialDictionaryRow(
                dictionary.name,
                state.installed.firstOrNull { it.id == dictionary.id },
                offer,
                dictionary.id in state.busy,
                onDownload = model::download,
                onRemove = { model.remove(dictionary.id) },
            )
        }
        TextButton(onClick = model::refresh, enabled = "catalog" !in state.busy) {
            Text(if ("catalog" in state.busy) "正在检查…" else "检查更新")
        }
    }
    SettingsFormSection("本地词典") {
        state.installed.filterNot { it.official }.forEach { dictionary ->
            DictionaryRow(dictionary.name, "MDict") {
                TextButton(onClick = { model.remove(dictionary.id) }, enabled = dictionary.id !in state.busy) {
                    Text("移除")
                }
            }
            HorizontalDivider()
        }
        TextButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = "import" !in state.busy) {
            Text(if ("import" in state.busy) "正在导入…" else "导入 .mdx")
        }
    }
    state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun OfficialDictionaryRow(
    name: String,
    installed: InstalledDictionary?,
    offer: DictionaryOffer?,
    busy: Boolean,
    onDownload: (DictionaryOffer) -> Unit,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val available = offer?.takeIf {
        installed == null || it.version > (installed.version ?: 0) ||
            (it.version == installed.version && installed.sha256.isEmpty())
    }
    val details = listOfNotNull(
        installed?.version?.let { "已安装 v$it" },
        available?.let { "v\${it.version} · \${Formatter.formatFileSize(context, it.bytes)}" },
    ).ifEmpty { listOf("未安装") }.joinToString(" · ")
    DictionaryRow(name, details) {
        when {
            busy -> Text("处理中")

            available != null -> TextButton(onClick = { onDownload(available) }) {
                Text(if (installed == null) "下载" else "更新")
            }
        }
        if (installed != null) {
            TextButton(onClick = onRemove, enabled = !busy) { Text("移除") }
        }
    }
}

@Composable
private fun DictionaryRow(name: String, details: String, actions: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium)
            Text(details, style = MaterialTheme.typography.bodySmall)
        }
        actions()
    }
}
