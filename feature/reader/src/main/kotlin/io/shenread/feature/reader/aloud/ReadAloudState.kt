package io.shenread.feature.reader.aloud

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 朗读状态。
 *
 * 放在进程级单例里而不是 Service 内部：Service 可能被系统重建，
 * UI 需要一个稳定的观察点；同时 ViewModel 也不需要 bind Service。
 */
data class ReadAloudState(
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val paragraphIndex: Int = 0,
    val paragraphCount: Int = 0,
    val chapterTitle: String = "",
    /**
     * 朗读失败原因。
     *
     * 最常见的是系统没有 TTS 引擎（精简 ROM、部分模拟器）。
     * 不给提示的话，用户点「朗读」只会看到按钮闪一下又变回去，完全不知道为什么。
     */
    val error: String? = null,
    val bookId: String? = null,
    val locator: io.shenread.core.model.book.ReadingLocator? = null,
    val spokenParagraph: io.shenread.core.model.book.EpubLocation? = null,
    val isLoading: Boolean = false,
    val isPreview: Boolean = false,
    val sleepRemainingSeconds: Long = 0,
    val stopAtChapterEnd: Boolean = false,
    val notice: String? = null,
    val excerpt: String = "",
    val chapterProgress: Float = 0f,
    val rate: Float = 1f,
)

internal fun ReadAloudState.activeFor(id: String) = bookId == id && (isPlaying || isPaused) && !isPreview

object ReadAloudStateHolder {
    private val _state = MutableStateFlow(ReadAloudState())
    val state: StateFlow<ReadAloudState> = _state.asStateFlow()

    @Volatile
    var chapterTitle: String = ""

    fun update(transform: (ReadAloudState) -> ReadAloudState) {
        _state.update(transform)
    }

    fun reset() {
        _state.value = ReadAloudState()
        chapterTitle = ""
    }
}
