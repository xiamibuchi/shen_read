package io.shenread.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.BookExportRepository
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.contracts.repository.StorageRepository
import io.shenread.core.data.aloud.SpeechEngineOption
import io.shenread.core.data.aloud.SpeechVoiceOption
import io.shenread.core.data.aloud.SystemVoiceCatalog
import io.shenread.core.data.translation.TranslationServiceSettingsStore
import io.shenread.core.datastore.AppearanceSettingsStore
import io.shenread.core.datastore.DownloadSettingsStore
import io.shenread.core.datastore.ReadAloudSettingsStore
import io.shenread.core.datastore.ReaderSettingsStore
import io.shenread.core.model.book.BookId
import io.shenread.core.model.privacy.PrivacyUnlockValidity
import io.shenread.core.model.settings.*
import io.shenread.core.model.translation.TranslationServiceSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface StorageState {
    data object Loading : StorageState
    data class Ready(val snapshot: StorageSnapshot) : StorageState
    data class Failed(val message: String) : StorageState
}

data class VoiceOptions(
    val engines: List<SpeechEngineOption> = emptyList(),
    val voices: List<SpeechVoiceOption> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val readerStore: ReaderSettingsStore,
    private val aloudStore: ReadAloudSettingsStore,
    private val voiceCatalog: SystemVoiceCatalog,
    private val downloadStore: DownloadSettingsStore,
    private val appearanceStore: AppearanceSettingsStore,
    private val storageRepository: StorageRepository,
    val exports: BookExportRepository,
    val appearanceAssets: io.shenread.core.data.repository.ReaderAppearanceAssets,
    private val privacy: PrivacyRepository,
    private val translationStore: TranslationServiceSettingsStore,
) : ViewModel() {
    internal val backups = SettingsBackupController(viewModelScope, exports) { messagesChannel.send(it) }
    val reader = readerStore.settings.stateIn(viewModelScope, SharingStarted.Eagerly, ReaderSettings())
    val dynamicColor = appearanceStore.dynamicColor.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val appAppearance = appearanceStore.settings.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        io.shenread.core.model.settings.AppAppearance(),
    )
    fun setAppTheme(theme: io.shenread.core.model.settings.AppTheme) {
        viewModelScope.launch { appearanceStore.setTheme(theme) }
    }
    fun setAppDarkMode(mode: io.shenread.core.model.settings.AppDarkMode) {
        viewModelScope.launch { appearanceStore.setDarkMode(mode) }
    }
    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { appearanceStore.setDynamicColor(enabled) }
    }
    val aloud = aloudStore.settings.stateIn(viewModelScope, SharingStarted.Eagerly, ReadAloudSettings())
    private val mutableVoiceOptions = MutableStateFlow(VoiceOptions())
    private val voiceRefresh = MutableStateFlow(0L)
    val voiceOptions = mutableVoiceOptions.asStateFlow()
    val concurrency = downloadStore.concurrency.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        DownloadSettingsStore.DEFAULT_CONCURRENCY,
    )
    val speedLimitBytesPerSecond = downloadStore.speedLimitBytesPerSecond.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        DownloadSettingsStore.DEFAULT_SPEED_LIMIT,
    )
    private val _storage = MutableStateFlow<StorageState>(StorageState.Loading)
    val storage = _storage.asStateFlow()
    private val _working = MutableStateFlow(false)
    val working = _working.asStateFlow()
    private val messagesChannel = Channel<String>(Channel.BUFFERED)
    val messages = messagesChannel.receiveAsFlow()
    val privacySettings = privacy.settings.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        io.shenread.core.model.privacy.PrivacySettings(),
    )
    val translationSettings = translationStore.settings.stateIn<TranslationServiceSettings?>(
        viewModelScope,
        SharingStarted.Eagerly,
        null,
    )
    private val savingTranslationSettings = MutableStateFlow(false)
    val translationSaving = savingTranslationSettings.asStateFlow()

    init {
        viewModelScope.launch {
            combine(aloud.map { it.engine }.distinctUntilChanged(), voiceRefresh) { engine, _ -> engine }
                .collectLatest { engine ->
                    loadVoiceOptions(engine)
                }
        }
    }

    @Suppress("TooGenericExceptionCaught") // External TTS engines can fail with different exception types.
    private suspend fun loadVoiceOptions(engine: String) {
        mutableVoiceOptions.value = VoiceOptions()
        try {
            mutableVoiceOptions.value = mutableVoiceOptions.value.copy(engines = voiceCatalog.engines())
            mutableVoiceOptions.value = mutableVoiceOptions.value.copy(
                voices = voiceCatalog.voices(engine),
                loading = false,
            )
        } catch (error: Exception) {
            if (error is CancellationException && error !is TimeoutCancellationException) throw error
            mutableVoiceOptions.value = mutableVoiceOptions.value.copy(
                loading = false,
                error = error.message ?: "语音引擎不可用，请检查系统语音设置",
            )
        }
    }

    fun restoreReaderDefaults() = action {
        readerStore.update(ReaderSettings(background = ReaderBackgroundPresets.white))
    }

    fun importBackground(uri: android.net.Uri) = action {
        val image = appearanceAssets.importImage(uri.toString(), "自定义图片")
        readerStore.update(
            readerStore.settings.first().copy(
                background = ReaderBackgroundPresets.white.copy(
                    id = "image-" + image.id.take(IMAGE_ID_PREFIX_LENGTH),
                    name = image.name,
                    imageId = image.id,
                    opacity = CUSTOM_IMAGE_OPACITY,
                ),
                nightMode = false,
            ),
        )
    }
    fun deleteBackgroundImage(id: String) = action { appearanceAssets.deleteImage(id) }

    fun updateReader(value: ReaderSettings) = action { readerStore.update(value) }
    fun updateAloud(value: ReadAloudSettings) = action { aloudStore.update(value) }
    fun refreshVoices() {
        voiceRefresh.update { it + 1 }
    }
    fun updateConcurrency(value: Int) = action { downloadStore.setConcurrency(value) }
    fun updateSpeedLimit(value: Int) = action { downloadStore.setSpeedLimitBytesPerSecond(value) }
    fun setPrivacyPassword(current: String, password: String) = action {
        if (privacy.settings.first().passwordConfigured) {
            check(privacy.verifyPassword(current)) { "当前密码不正确" }
        }
        privacy.setPassword(password)
    }
    fun setPrivacyBiometric(enabled: Boolean) = action { privacy.setBiometricEnabled(enabled) }
    fun setPrivacyValidity(value: PrivacyUnlockValidity) = action { privacy.setValidity(value) }
    fun setPrivacyGracePeriod(ms: Long) = action { privacy.setGracePeriod(ms) }
    fun updateTranslation(value: TranslationServiceSettings) {
        if (!savingTranslationSettings.compareAndSet(expect = false, update = true)) return
        action {
            try {
                translationStore.update(value)
                translationSettings.first { it == value }
                messagesChannel.send("翻译设置已保存")
            } finally {
                savingTranslationSettings.value = false
            }
        }
    }
    override fun onCleared() {
        backups.close()
        super.onCleared()
    }

    private companion object {
        const val IMAGE_ID_PREFIX_LENGTH = 16
        const val CUSTOM_IMAGE_OPACITY = .3f
    }

    fun refresh() = action { _storage.value = StorageState.Ready(storageRepository.snapshot()) }

    fun clear(kind: StorageKind, bookId: BookId?) {
        if (_working.value) return
        _working.value = true
        action {
            try {
                storageRepository.clear(kind, bookId)
                _storage.value = StorageState.Ready(storageRepository.snapshot())
                messagesChannel.send("缓存已清理")
            } finally {
                _working.value = false
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun action(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val message = error.message ?: "操作失败，请重试"
                if (_storage.value is StorageState.Loading) _storage.value = StorageState.Failed(message)
                messagesChannel.send(message)
            }
        }
    }
}
