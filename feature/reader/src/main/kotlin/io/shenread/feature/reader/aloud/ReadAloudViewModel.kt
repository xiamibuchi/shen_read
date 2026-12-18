package io.shenread.feature.reader.aloud

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.data.aloud.SpeechEngineOption
import io.shenread.core.data.aloud.SpeechVoiceOption
import io.shenread.core.data.aloud.SystemVoiceCatalog
import io.shenread.core.data.repository.ReadAloudSettingsRepository
import io.shenread.core.model.settings.ReadAloudSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject

data class ReadAloudOptions(
    val engines: List<SpeechEngineOption> = emptyList(),
    val voices: List<SpeechVoiceOption> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
)

@HiltViewModel
class ReadAloudViewModel @Inject constructor(
    private val repository: ReadAloudSettingsRepository,
    private val catalog: SystemVoiceCatalog,
    private val bookmarks: io.shenread.core.data.repository.BookmarkRepository,
    private val resolvePosition: io.shenread.core.domain.usecase.ResolveReadingPositionUseCase,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val configuration = MutableStateFlow(ReadAloudSettings())
    val settings = configuration.asStateFlow()
    private val catalogState = MutableStateFlow(ReadAloudOptions())
    val options = catalogState.asStateFlow()
    private var catalogJob: Job? = null
    private var loadedEngine: String? = null
    private var bookmarkJob: Job? = null

    init {
        viewModelScope.launch {
            repository.settings.collect {
                configuration.value = it
                if (loadedEngine != it.engine) refresh()
            }
        }
    }

    // Engine package calls can fail independently of the app; keep the settings panel usable.
    @Suppress("TooGenericExceptionCaught")
    fun refresh() {
        catalogJob?.cancel()
        val engine = configuration.value.engine
        loadedEngine = engine
        catalogJob = viewModelScope.launch {
            try {
                catalogState.value = ReadAloudOptions(engines = catalog.engines())
                val voices = catalog.voices(engine)
                catalogState.value = catalogState.value.copy(voices = voices, loading = false)
            } catch (error: Exception) {
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                catalogState.value = catalogState.value.copy(
                    loading = false,
                    error = if (error is TimeoutCancellationException) {
                        "读取音色超时，请检查语音引擎后刷新"
                    } else {
                        error.message
                            ?: "语音引擎不可用，请检查系统语音设置后刷新"
                    },
                )
            }
        }
    }

    fun chooseEngine(engine: String) = save(configuration.value.copy(engine = engine, voice = ""))
    fun chooseVoice(voice: String) = save(configuration.value.copy(voice = voice))
    fun setRate(rate: Float) = save(configuration.value.copy(rate = rate))

    private fun save(settings: ReadAloudSettings) {
        configuration.value = settings.normalized()
        viewModelScope.launch {
            try {
                repository.update(settings)
                val speech = ReadAloudStateHolder.state.value
                if (speech.isPlaying || speech.isPaused || speech.isPreview) {
                    ReadAloudService.command(context, ReadAloudService.CONFIGURE)
                }
            } catch (_: java.io.IOException) {
                catalogState.value = catalogState.value.copy(error = "听书设置暂未保存，请重试")
            }
        }
    }

    fun preview() = ReadAloudService.command(
        context,
        if (ReadAloudStateHolder.state.value.isPreview) ReadAloudService.PAUSE else ReadAloudService.PREVIEW,
    )
    fun command(action: String, minutes: Int = 0) = ReadAloudService.command(context, action, minutes)
    fun seek(fraction: Float) = ReadAloudService.seek(context, fraction)

    @Suppress("TooGenericExceptionCaught")
    fun jump(bookmark: io.shenread.core.model.book.Bookmark) {
        bookmarkJob?.cancel()
        bookmarkJob = viewModelScope.launch {
            try {
                val speech = ReadAloudStateHolder.state.value
                if (!speech.activeFor(bookmark.bookId.value)) return@launch
                val locator = bookmark.locator
                val target = if (speech.locator?.epub != null) {
                    require(locator?.epub != null && locator.revision == speech.locator?.revision) {
                        "此书签属于其他图书版本，原书签和备注已保留"
                    }
                    locator
                } else {
                    val anchor = bookmarks.mappedLocator(bookmark.bookId, bookmark.id) ?: locator
                        ?: error("此书签需要先在原文中确认位置")
                    val match = resolvePosition(bookmark.bookId, anchor, bookmark.chapterTitle)
                    require(match.kind == io.shenread.core.model.book.AnchorMatchKind.EXACT) { "此书签需要先在原文中确认位置" }
                    requireNotNull(match.locator)
                }
                if (ReadAloudStateHolder.state.value.activeFor(bookmark.bookId.value)) {
                    ReadAloudService.jump(
                        context,
                        target.chapterIndex,
                        target.offsetInChapter ?: bookmark.charOffset.toLong(),
                        target.epub,
                    )
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                catalogState.value = catalogState.value.copy(error = error.message ?: "无法切换到此书签，请在原文中查看")
            }
        }
    }
}
