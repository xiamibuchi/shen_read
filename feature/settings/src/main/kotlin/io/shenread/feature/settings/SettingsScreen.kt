package io.shenread.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.datastore.DownloadSettingsStore
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.ShenTopAppBar
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookId
import io.shenread.core.model.privacy.PrivacySettings
import io.shenread.core.model.privacy.PrivacyUnlockValidity
import io.shenread.core.model.settings.*
import io.shenread.core.ui.component.NumberSlider
import io.shenread.core.ui.component.SettingsFormRow
import io.shenread.core.ui.component.SettingsFormSection
import io.shenread.core.ui.component.SettingsFormSwitch
import io.shenread.core.ui.component.SpeechChoiceDialog
import io.shenread.core.ui.component.SpeechSettingsSection
import java.util.Locale

private const val KILOBYTE = 1024.0
private const val MEGABYTE = 1_048_576.0
private const val PRIVACY_PASSWORD_LENGTH = 6

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onSources: () -> Unit,
    onReplaceRules: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
    onDownloads: () -> Unit = {},
    section: SettingsSection? = null,
    onSection: (SettingsSection) -> Unit = {},
    onBookshelf: () -> Unit = {},
    biometricAvailable: Boolean = false,
    onBiometricRequest: (Boolean, () -> Unit) -> Unit = { _, _ -> },
) {
    val snackbar = remember { SnackbarHostState() }
    var pending by remember { mutableStateOf<Pair<StorageKind, BookId?>?>(null) }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = { SettingsHeader(section?.title ?: "设置", section != null, onBack) },
    ) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
            val contentWidth = if (section == null) maxWidth else maxWidth.coerceAtMost(640.dp)
            Column(
                Modifier.width(contentWidth).align(Alignment.TopCenter).verticalScroll(rememberScrollState())
                    .padding(horizontal = if (section == null) 0.dp else 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (section == null) {
                    SettingsHome(onSection)
                } else if (section == SettingsSection.TRANSLATION) {
                    TranslationSettingsSection(viewModel)
                } else if (section == SettingsSection.DICTIONARY) {
                    DictionarySettingsSection(snackbar)
                } else {
                    SettingsSectionContent(
                        section,
                        viewModel,
                        onSources,
                        onReplaceRules,
                        onDownloads,
                        onBookshelf,
                        biometricAvailable,
                        onBiometricRequest,
                    ) {
                            kind,
                            id,
                        ->
                        pending = kind to id
                    }
                }
            }
        }
    }
    pending?.let { (kind, id) ->
        ClearStorageDialog(kind, onDismiss = { pending = null }) {
            pending = null
            viewModel.clear(kind, id)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsHeader(title: String, detail: Boolean, onBack: () -> Unit) {
    if (!detail) {
        ShenTopAppBar(
            title = { Text(title, fontSize = 16.sp) },
            containerColor = MaterialTheme.colorScheme.background,
            navigationIcon = {
                if (io.shenread.core.designsystem.component.LocalRootNavigation.current == null) {
                    ShenIconButton(onClick = onBack) {
                        io.shenread.core.designsystem.component.ShenIcon(
                            io.shenread.core.designsystem.component.ShenIcon.BACK,
                            "返回设置",
                            Modifier.size(20.dp),
                        )
                    }
                }
            },
        )
        return
    }
    Row(
        Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .height(48.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        if (detail || io.shenread.core.designsystem.component.LocalRootNavigation.current == null) {
            ShenIconButton(onClick = onBack) {
                io.shenread.core.designsystem.component.ShenIcon(
                    io.shenread.core.designsystem.component.ShenIcon.BACK,
                    "返回设置",
                    Modifier.size(20.dp),
                )
            }
        } else {
            Spacer(Modifier.width(16.dp))
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun SettingsSectionContent(
    section: SettingsSection,
    model: SettingsViewModel,
    sources: () -> Unit,
    replace: () -> Unit,
    downloads: () -> Unit,
    bookshelf: () -> Unit,
    biometricAvailable: Boolean,
    onBiometricRequest: (Boolean, () -> Unit) -> Unit,
    clear: (StorageKind, BookId?) -> Unit,
) {
    when (section) {
        SettingsSection.APPEARANCE -> {
            val appearance by model.appAppearance.collectAsStateWithLifecycle()
            AppearanceSettingsSection(appearance, model::setAppDarkMode, model::setAppTheme)
        }

        SettingsSection.READING -> {
            val reader by model.reader.collectAsStateWithLifecycle()
            ReaderOptions(reader, model::updateReader, model)
        }

        SettingsSection.ALOUD -> AloudOptions(model)

        SettingsSection.TRANSLATION, SettingsSection.DICTIONARY -> Unit

        SettingsSection.SOURCES -> {
            SettingsBlock("书源与规则", dividerAfter = false) {
                SettingsAction("书源管理与导入导出", sources)
                SettingsAction("替换规则与导入导出", replace)
            }
        }

        SettingsSection.DOWNLOADS -> {
            val concurrency by model.concurrency.collectAsStateWithLifecycle()
            val speedLimit by model.speedLimitBytesPerSecond.collectAsStateWithLifecycle()
            var selectedConcurrency by remember(concurrency) { mutableFloatStateOf(concurrency.toFloat()) }
            var selectedSpeed by remember(speedLimit) { mutableFloatStateOf(speedLimit / KILOBYTE.toFloat()) }
            val minConcurrency = DownloadSettingsStore.MIN_CONCURRENCY.toFloat()
            val maxConcurrency = DownloadSettingsStore.MAX_CONCURRENCY.toFloat()
            SettingsFormSection("下载管理", dividerAfter = false) {
                SettingsFormRow("查看下载任务", onClick = downloads)
                NumberSlider(
                    modifier = Modifier.padding(horizontal = 4.dp),
                    value = selectedConcurrency,
                    onValueChange = { selectedConcurrency = it },
                    onValueChangeFinished = { model.updateConcurrency(selectedConcurrency.toInt()) },
                    range = minConcurrency..maxConcurrency,
                    step = 1f,
                    valueLabel = { "${it.toInt()} 路并发" },
                    lowerLabel = "串行",
                    upperLabel = "最多 32 路",
                )
                Text(
                    "并发越高越快，但更容易被站点限流；书源自带限速仍会生效。",
                    modifier = Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                NumberSlider(
                    modifier = Modifier.padding(horizontal = 4.dp),
                    value = selectedSpeed,
                    onValueChange = { selectedSpeed = it },
                    onValueChangeFinished = {
                        model.updateSpeedLimit((selectedSpeed * KILOBYTE).toInt())
                    },
                    range = 0f..(DownloadSettingsStore.MAX_SPEED_LIMIT / KILOBYTE).toFloat(),
                    step = 64f,
                    valueLabel = { if (it <= 0f) "不限速" else "${it.toInt()} KB/s" },
                    lowerLabel = "不限速",
                    upperLabel = "20 MB/s",
                )
                Text(
                    "限制下载文件和音视频的网络读取速度；不限速不额外等待。",
                    modifier = Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SettingsSection.STORAGE -> StorageOptions(model, clear)

        SettingsSection.BACKUP -> {
            BackupSettingsSection(model, bookshelf)
            SourceBackupSettingsSection()
        }

        SettingsSection.SYNC -> ProgressSyncSettingsSection()

        SettingsSection.LAN -> LanSettingsSection()

        SettingsSection.PRIVACY -> {
            val privacy by model.privacySettings.collectAsStateWithLifecycle()
            PrivacyOptions(privacy, biometricAvailable, model::setPrivacyPassword, { enabled ->
                if (enabled) {
                    onBiometricRequest(true) { model.setPrivacyBiometric(true) }
                } else {
                    model.setPrivacyBiometric(false)
                }
            }, model::setPrivacyValidity, model::setPrivacyGracePeriod)
        }
    }
}

@Composable
private fun PrivacyOptions(
    settings: PrivacySettings,
    biometricAvailable: Boolean,
    savePassword: (String, String) -> Unit,
    setBiometric: (Boolean) -> Unit,
    setValidity: (PrivacyUnlockValidity) -> Unit,
    setGracePeriod: (Long) -> Unit,
) {
    var passwordDialog by remember { mutableStateOf(false) }
    SettingsFormSection("私密密码") {
        Text(
            if (settings.passwordConfigured) "已设置密码；修改后会立即使当前解锁失效。" else "设置后才能标记和查看私密内容。",
            modifier = Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SettingsFormRow(
            "密码",
            value = if (settings.passwordConfigured) "已设置" else "未设置",
            onClick = { passwordDialog = true },
        )
    }
    if (passwordDialog) {
        PrivacyPasswordDialog(
            configured = settings.passwordConfigured,
            savePassword = savePassword,
            onDismiss = { passwordDialog = false },
        )
    }
    SettingsFormSection("验证方式") {
        SettingsFormSwitch(
            "系统生物识别",
            if (biometricAvailable) "使用系统指纹或面容；不可用时仍可使用私密密码" else "当前设备没有可用的系统生物识别",
            settings.biometricEnabled,
            change = setBiometric,
        )
    }
    SettingsFormSection("解锁有效期", dividerAfter = false) {
        SettingsFormRow(
            "每次",
            "每次重新进入私密内容时验证",
            trailing = { RadioButton(settings.validity == PrivacyUnlockValidity.EACH_TIME, null) },
            onClick = { setValidity(PrivacyUnlockValidity.EACH_TIME) },
        )
        SettingsFormRow(
            "退后台后重验",
            "回到应用后超过宽限时间才重新验证",
            trailing = { RadioButton(settings.validity == PrivacyUnlockValidity.AFTER_BACKGROUND, null) },
            onClick = { setValidity(PrivacyUnlockValidity.AFTER_BACKGROUND) },
        )
        if (settings.validity == PrivacyUnlockValidity.AFTER_BACKGROUND) {
            val labels = mapOf(0L to "立即", 15_000L to "15 秒", 30_000L to "30 秒", 60_000L to "1 分钟", 300_000L to "5 分钟")
            SettingsFormRow(
                "宽限时间",
                "默认 30 秒",
                value = labels[settings.gracePeriodMs] ?: "${settings.gracePeriodMs / 1000} 秒",
                onClick = {
                    val current = PrivacySettings.GRACE_PERIODS_MS.indexOf(settings.gracePeriodMs).coerceAtLeast(0)
                    setGracePeriod(
                        PrivacySettings.GRACE_PERIODS_MS[
                            (current + 1) %
                                PrivacySettings.GRACE_PERIODS_MS.size,
                        ],
                    )
                },
            )
        }
    }
}

@Composable
private fun PrivacyPasswordDialog(configured: Boolean, savePassword: (String, String) -> Unit, onDismiss: () -> Unit) {
    var current by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val valid = password.length == PRIVACY_PASSWORD_LENGTH && confirm == password &&
        (!configured || current.length == PRIVACY_PASSWORD_LENGTH)
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (configured) "修改私密密码" else "设置私密密码") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (configured) PrivacyPasswordField(current, { current = it }, "当前密码")
                PrivacyPasswordField(password, { password = it }, "新密码（固定 $PRIVACY_PASSWORD_LENGTH 个字符）")
                PrivacyPasswordField(
                    confirm,
                    { confirm = it },
                    hint = "再次输入密码",
                    errorMessage = if (confirm.isNotEmpty() && confirm != password) "两次输入不一致" else null,
                )
                Text("密码需要正好 $PRIVACY_PASSWORD_LENGTH 个字符", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    savePassword(current, password)
                    onDismiss()
                },
                enabled = valid,
            ) { Text(if (configured) "修改" else "设置") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun PrivacyPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    errorMessage: String? = null,
) {
    FilledTextField(
        value,
        { if (it.length <= PRIVACY_PASSWORD_LENGTH) onValueChange(it) },
        hint = hint,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        errorMessage = errorMessage,
    )
}

@Composable
private fun AloudOptions(model: SettingsViewModel) {
    val aloud by model.aloud.collectAsStateWithLifecycle()
    val voiceOptions by model.voiceOptions.collectAsStateWithLifecycle()
    var selectedRate by remember(aloud.rate) { mutableFloatStateOf(aloud.rate) }
    SettingsFormSection("语速设置") {
        NumberSlider(
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp),
            value = selectedRate,
            onValueChange = { selectedRate = it },
            onValueChangeFinished = { model.updateAloud(aloud.copy(rate = selectedRate).normalized()) },
            range = ReadAloudSettings.MIN_RATE..ReadAloudSettings.MAX_RATE,
            step = 0.1f,
            valueLabel = { "${String.format(Locale.ROOT, "%.1f", it)} 倍" },
            lowerLabel = "慢",
            upperLabel = "快",
        )
    }
    VoiceSettings(aloud, voiceOptions, model::updateAloud, model::refreshVoices)
}

@Composable
private fun StorageOptions(model: SettingsViewModel, clear: (StorageKind, BookId?) -> Unit) {
    val storage by model.storage.collectAsStateWithLifecycle()
    val working by model.working.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.refresh() }
    SettingsBlock("缓存占用", "清理会先停止相关下载，保留目录、书签、标注和阅读进度。") {
        SettingsAction("刷新容量", model::refresh, enabled = !working)
        when (val state = storage) {
            StorageState.Loading -> ShenCircularProgress()
            is StorageState.Failed -> Text(state.message, color = MaterialTheme.colorScheme.error)
            is StorageState.Ready -> Text("可清理缓存合计：${bytes(state.snapshot.cacheBytes)}")
        }
        io.shenread.core.designsystem.component.StableLinearProgress(working)
    }
    (storage as? StorageState.Ready)?.let { StorageContent(it.snapshot, !working, clear) }
}

@Composable
private fun ClearStorageDialog(kind: StorageKind, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("确认清理缓存") },
        text = { Text(if (kind == StorageKind.MEDIA) "清理音视频缓存会先停止当前播放。" else "离线缓存清理后可能需要重新下载。本地 TXT 原件与标注会保留。") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("确认清理") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ReaderOptions(reader: ReaderSettings, update: (ReaderSettings) -> Unit, model: SettingsViewModel) {
    var background by remember { mutableStateOf(false) }
    val images by model.appearanceAssets.images.collectAsStateWithLifecycle(emptyList())
    if (background) {
        io.shenread.core.ui.component.ReaderBackgroundSheet(
            reader,
            update,
            images,
            { model.appearanceAssets.imageFile(it)?.path },
            model::importBackground,
            model::deleteBackgroundImage,
        ) {
            background =
                false
        }
    }
    io.shenread.core.ui.component.ReadingSettingsForm(reader, update, onBackground = { background = true })
    io.shenread.core.ui.component.ReaderDefaultsSection(model::restoreReaderDefaults)
}

@Composable
private fun VoiceSettings(
    value: ReadAloudSettings,
    options: VoiceOptions,
    save: (ReadAloudSettings) -> Unit,
    refresh: () -> Unit,
) {
    var choosing by remember { mutableStateOf<String?>(null) }
    SpeechSettingsSection(
        settings = value,
        engines = options.engines.map { it.id to it.label },
        voices = options.voices.map { it.id to it.label },
        loading = options.loading,
        error = options.error,
        onEngine = { choosing = "engine" },
        onVoice = { choosing = "voice" },
        refresh = refresh,
    )
    choosing?.let { type ->
        VoiceChoiceDialog(type, value, options, save) { choosing = null }
    }
}

@Composable
private fun VoiceChoiceDialog(
    type: String,
    value: ReadAloudSettings,
    options: VoiceOptions,
    save: (ReadAloudSettings) -> Unit,
    dismiss: () -> Unit,
) {
    val isEngine = type == "engine"
    val entries = if (isEngine) {
        listOf("" to "跟随系统") + options.engines.map { it.id to it.label }
    } else {
        listOf("" to "默认中文音色") + options.voices.map { it.id to it.label }
    }
    SpeechChoiceDialog(
        title = if (isEngine) "语音引擎" else "选择音色",
        entries = entries,
        selected = if (isEngine) value.engine else value.voice,
        loading = options.loading,
        select = { id -> save(if (isEngine) value.copy(engine = id, voice = "") else value.copy(voice = id)) },
        dismiss = dismiss,
    )
}

@Composable
private fun StorageContent(snapshot: StorageSnapshot, enabled: Boolean, clear: (StorageKind, BookId?) -> Unit) {
    SettingsBlock("按类型清理", "正文容量为内容字节数；图片和音视频显示文件占用。") {
        listOf(
            Triple("正文", snapshot.chapterBytes, StorageKind.CHAPTERS),
            Triple("图片", snapshot.imageBytes, StorageKind.IMAGES),
            Triple("音视频", snapshot.mediaBytes, StorageKind.MEDIA),
            Triple("临时文件", snapshot.temporaryBytes, StorageKind.TEMPORARY),
        ).forEach { (name, size, kind) ->
            SettingsAction("清理${name}缓存 · ${bytes(size)}", { clear(kind, null) }, enabled = enabled && size > 0)
        }
    }
    SettingsBlock("本地文件", "本地 TXT 原件与索引是持久资产，不随缓存清理。", dividerAfter = snapshot.books.isNotEmpty()) {
        Text("本地文件占用：${bytes(snapshot.localAssetBytes)}", style = MaterialTheme.typography.bodyMedium)
    }
    if (snapshot.books.isNotEmpty()) {
        SettingsBlock("按图书清理正文", dividerAfter = false) {
            snapshot.books.forEachIndexed { index, book ->
                if (index > 0) HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(book.name.ifBlank { "未命名图书" }, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "${book.chapters} 章 · ${bytes(book.bytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SettingsAction("清理这本书的正文", { clear(StorageKind.CHAPTERS, book.id) }, enabled = enabled)
                }
            }
        }
    }
}

private fun bytes(value: Long): String = when {
    value >= MEGABYTE -> String.format(Locale.ROOT, "%.1f MB", value / MEGABYTE)
    value >= KILOBYTE -> String.format(Locale.ROOT, "%.1f KB", value / KILOBYTE)
    else -> "$value B"
}
