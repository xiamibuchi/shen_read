package io.shenread.feature.settings

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.data.dictionary.DictionaryDownloadProgress
import io.shenread.core.data.dictionary.DictionaryOffer
import io.shenread.core.data.dictionary.DictionaryStore
import io.shenread.core.data.dictionary.InstalledDictionary
import io.shenread.core.designsystem.component.MoreMenu
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

internal enum class DictionaryCatalogStatus { LOADING, READY, FAILED }

internal sealed interface DictionaryDownloadStatus {
    data class Downloading(val percent: Int) : DictionaryDownloadStatus
    data object Installing : DictionaryDownloadStatus
    data class Failed(val installing: Boolean) : DictionaryDownloadStatus

    val running get() = this !is Failed
}

private const val FULL_PERCENT = 100

internal data class DictionarySettingsState(
    val installed: List<InstalledDictionary>? = null,
    val offers: Map<String, DictionaryOffer> = emptyMap(),
    val catalog: DictionaryCatalogStatus = DictionaryCatalogStatus.LOADING,
    val busy: Set<String> = emptySet(),
    val downloads: Map<String, DictionaryDownloadStatus> = emptyMap(),
    val installedReadFailed: Boolean = false,
)

@HiltViewModel
internal class DictionarySettingsViewModel @Inject constructor(private val store: DictionaryStore) : ViewModel() {
    private val mutableState = MutableStateFlow(DictionarySettingsState())
    val state = mutableState.asStateFlow()
    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()
    private var catalogJob: Job? = null

    init {
        refresh()
    }

    @Suppress("TooGenericExceptionCaught")
    fun refresh() {
        if (state.value.catalog == DictionaryCatalogStatus.LOADING && catalogJob?.isActive == true) return
        mutableState.update { it.copy(catalog = DictionaryCatalogStatus.LOADING) }
        catalogJob = viewModelScope.launch {
            readInstalled()
            try {
                readOffers(refresh = false)
                readOffers(refresh = true)
                readInstalled()
                mutableState.update { it.copy(catalog = DictionaryCatalogStatus.READY) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                mutableState.update { it.copy(catalog = DictionaryCatalogStatus.FAILED) }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun download(offer: DictionaryOffer) {
        val id = offer.id
        if (operationRunning(id)) return
        setDownloadStatus(id, DictionaryDownloadStatus.Downloading(0))
        viewModelScope.launch {
            try {
                val installed = store.download(offer) { progress ->
                    val status = when (progress) {
                        is DictionaryDownloadProgress.Receiving -> {
                            val percent = (progress.bytes * FULL_PERCENT / offer.bytes).toInt()
                            DictionaryDownloadStatus.Downloading(percent.coerceAtMost(FULL_PERCENT - 1))
                        }

                        DictionaryDownloadProgress.Installing -> DictionaryDownloadStatus.Installing
                    }
                    setDownloadStatus(id, status)
                }
                readInstalled()
                setDownloadStatus(id, null)
                messageChannel.trySend("已安装「${installed.name}」")
            } catch (cancelled: CancellationException) {
                setDownloadStatus(id, null)
                throw cancelled
            } catch (_: Exception) {
                val installing = state.value.downloads[id] == DictionaryDownloadStatus.Installing
                setDownloadStatus(id, DictionaryDownloadStatus.Failed(installing))
            }
        }
    }

    fun import(uri: Uri) = run("import", "无法导入词典，请检查 .mdx 格式") {
        val installed = store.import(uri)
        "已导入「${installed.name}」"
    }

    fun remove(id: String) = run(id, "无法移除词典") {
        store.remove(id)
        setDownloadStatus(id, null)
        "已移除词典"
    }

    private fun operationRunning(id: String): Boolean =
        id in state.value.busy || state.value.downloads[id]?.running == true

    private fun setDownloadStatus(id: String, status: DictionaryDownloadStatus?) {
        mutableState.update { current ->
            when {
                current.downloads[id] == status -> current
                status == null -> current.copy(downloads = current.downloads - id)
                else -> current.copy(downloads = current.downloads + (id to status))
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun readInstalled() {
        try {
            val installed = store.installed()
            mutableState.update { it.copy(installed = installed, installedReadFailed = false) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            mutableState.update { it.copy(installedReadFailed = true) }
        }
    }

    private suspend fun readOffers(refresh: Boolean) {
        val offers = store.offers(refresh).groupBy { it.id }.mapValues { (_, versions) ->
            versions.maxBy { it.version }
        }
        mutableState.update { it.copy(offers = offers) }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun run(key: String, error: String, action: suspend () -> String) {
        if (operationRunning(key)) return
        mutableState.update { it.copy(busy = it.busy + key) }
        viewModelScope.launch {
            try {
                val message = action()
                readInstalled()
                messageChannel.trySend(message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                messageChannel.trySend(error)
            } finally {
                mutableState.update { it.copy(busy = it.busy - key) }
            }
        }
    }
}

@Composable
internal fun DictionarySettingsSection(
    snackbar: SnackbarHostState,
    model: DictionarySettingsViewModel = hiltViewModel(),
) {
    val state by model.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::import)
    }
    LaunchedEffect(model, snackbar) { model.messages.collect { snackbar.showSnackbar(it) } }
    DictionarySettingsContent(state, model::refresh, { picker.launch(arrayOf("*/*")) }, model::download, model::remove)
}

@Composable
internal fun DictionarySettingsContent(
    state: DictionarySettingsState,
    onRefresh: () -> Unit,
    onImport: () -> Unit,
    onDownload: (DictionaryOffer) -> Unit,
    onRemove: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        OfficialDictionaries(state, onRefresh, onDownload, onRemove)
        LocalDictionaries(state, onImport, onRemove)
    }
}

@Composable
private fun OfficialDictionaries(
    state: DictionarySettingsState,
    onRefresh: () -> Unit,
    onDownload: (DictionaryOffer) -> Unit,
    onRemove: (String) -> Unit,
) {
    val installed = state.installed.orEmpty().filter { it.official }.associateBy { it.id }
    Column {
        DictionaryRow("官方词典", section = true) {
            when (state.catalog) {
                DictionaryCatalogStatus.LOADING -> DictionaryProgress()

                DictionaryCatalogStatus.READY -> DictionaryActionSlot {
                    ShenIconButton(onClick = onRefresh) {
                        ShenIcon(ShenIcon.REFRESH, "检查更新", Modifier.size(20.dp))
                    }
                }

                DictionaryCatalogStatus.FAILED -> DictionaryAction("重试", onRefresh)
            }
        }
        if (state.installedReadFailed) {
            DictionaryNotice("无法读取已安装的词典")
        } else if (state.installed == null || (installed.isEmpty() && state.offers.isEmpty())) {
            when (state.catalog) {
                DictionaryCatalogStatus.LOADING -> DictionaryNotice("正在获取词典列表…")
                DictionaryCatalogStatus.FAILED -> DictionaryNotice("暂时无法获取词典列表")
                DictionaryCatalogStatus.READY -> Unit
            }
        } else {
            DictionaryStore.OFFICIAL.forEachIndexed { index, dictionary ->
                if (index > 0) DictionaryDivider()
                OfficialDictionaryRow(
                    dictionary.name,
                    installed[dictionary.id],
                    state.offers[dictionary.id],
                    state.downloads[dictionary.id],
                    removing = dictionary.id in state.busy,
                    onDownload = onDownload,
                    onRemove = { onRemove(dictionary.id) },
                )
            }
            if (state.catalog == DictionaryCatalogStatus.FAILED) DictionaryNotice("检查更新失败")
        }
    }
}

@Composable
private fun LocalDictionaries(state: DictionarySettingsState, onImport: () -> Unit, onRemove: (String) -> Unit) {
    val local = state.installed.orEmpty().filterNot { it.official }
    Column {
        DictionaryRow("本地词典", section = true) {
            if ("import" in state.busy) DictionaryProgress() else DictionaryAction("导入", onImport)
        }
        when {
            "import" in state.busy -> DictionaryNotice("正在导入词典…")
            state.installedReadFailed -> DictionaryNotice("无法读取本地词典")
            state.installed == null -> DictionaryNotice("正在读取本地词典…")
            local.isEmpty() -> DictionaryNotice("支持导入 .mdx 文件")
        }
        local.forEachIndexed { index, dictionary ->
            if (index > 0) DictionaryDivider()
            val removing = dictionary.id in state.busy
            DictionaryRow(dictionary.name, details = if (removing) "正在移除…" else null) {
                if (removing) {
                    DictionaryProgress()
                } else {
                    DictionaryActionSlot { DictionaryRemoveMenu(dictionary.name) { onRemove(dictionary.id) } }
                }
            }
        }
    }
}

@Composable
private fun OfficialDictionaryRow(
    name: String,
    installed: InstalledDictionary?,
    offer: DictionaryOffer?,
    download: DictionaryDownloadStatus?,
    removing: Boolean,
    onDownload: (DictionaryOffer) -> Unit,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val available = offer?.takeIf {
        installed == null || it.version > (installed.version ?: 0) ||
            (it.version == installed.version && installed.sha256.isEmpty())
    }
    val installedVersion = installed?.version
    val installedLabel = installedVersion?.let { "已安装 v$it" }
    val status = when (download) {
        is DictionaryDownloadStatus.Downloading -> "正在下载 ${download.percent}%"
        DictionaryDownloadStatus.Installing -> "正在安装…"
        is DictionaryDownloadStatus.Failed -> if (download.installing) "安装失败" else "下载失败"
        null -> null
    }
    val details = when {
        removing -> "正在移除…"

        status != null -> listOfNotNull(installedLabel, status).joinToString(" · ")

        installedVersion != null && available != null && available.version != installedVersion ->
            "已安装 v$installedVersion · 可更新至 v${available.version}"

        installedLabel != null -> installedLabel

        available != null -> "v${available.version} · ${Formatter.formatFileSize(context, available.bytes)}"

        else -> "暂不可下载"
    }
    DictionaryRow(name, details, error = !removing && download is DictionaryDownloadStatus.Failed) {
        OfficialDictionaryActions(name, installed != null, available, download, removing, onDownload, onRemove)
    }
}

@Composable
private fun OfficialDictionaryActions(
    name: String,
    hasInstalled: Boolean,
    available: DictionaryOffer?,
    download: DictionaryDownloadStatus?,
    removing: Boolean,
    onDownload: (DictionaryOffer) -> Unit,
    onRemove: () -> Unit,
) {
    when {
        removing -> DictionaryProgress()

        download is DictionaryDownloadStatus.Downloading -> DictionaryActionSlot {
            ShenLinearProgress(
                progress = { download.percent / FULL_PERCENT.toFloat() },
                modifier = Modifier.size(width = 44.dp, height = 3.dp),
                continuousTrack = true,
            )
        }

        download == DictionaryDownloadStatus.Installing -> DictionaryProgress()

        available != null -> {
            if (hasInstalled) DictionaryRemoveMenu(name, onRemove)
            val action = when {
                download is DictionaryDownloadStatus.Failed -> "重试"
                !hasInstalled -> "下载"
                else -> "更新"
            }
            DictionaryAction(action) { onDownload(available) }
        }

        hasInstalled -> DictionaryActionSlot { DictionaryRemoveMenu(name, onRemove) }
    }
}

@Composable
private fun DictionaryRow(
    name: String,
    details: String? = null,
    section: Boolean = false,
    error: Boolean = false,
    actions: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (section) 48.dp else 64.dp)
            .padding(horizontal = 4.dp, vertical = if (section) 0.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                name,
                modifier = if (section) Modifier.semantics { heading() } else Modifier,
                style = if (section) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyLarge,
            )
            details?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        actions()
    }
}

@Composable
private fun DictionaryAction(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.widthIn(min = 64.dp).heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
    ) { Text(label) }
}

@Composable
private fun DictionaryActionSlot(content: @Composable () -> Unit) {
    Box(Modifier.widthIn(min = 64.dp).heightIn(min = 48.dp), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun DictionaryProgress() {
    DictionaryActionSlot { ShenCircularProgress(Modifier.size(18.dp), strokeWidth = 2.dp) }
}

@Composable
private fun DictionaryRemoveMenu(name: String, onRemove: () -> Unit) {
    var expanded by rememberSaveable(name) { mutableStateOf(false) }
    MoreMenu(
        expanded,
        { expanded = false },
        minWidth = 128.dp,
        verticalPadding = 0.dp,
        trigger = {
            ShenIconButton(onClick = { expanded = true }) {
                ShenIcon(ShenIcon.MORE, "$name 的更多操作", Modifier.size(20.dp))
            }
        },
    ) {
        ShenDropdownMenuItem(
            text = { Text("移除", color = MaterialTheme.colorScheme.error) },
            onClick = {
                expanded = false
                onRemove()
            },
        )
    }
}

@Composable
private fun DictionaryNotice(message: String) {
    Text(
        message,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun DictionaryDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
}
