package io.shenread.feature.reader.media

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.data.repository.MediaLyricsRepository
import io.shenread.core.datastore.LyricOffsetStore
import io.shenread.core.model.book.LrcLyrics
import io.shenread.core.model.book.ReadingSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import javax.inject.Inject

internal data class MediaLyricsRequest(
    val sourceKey: String,
    val chapterKey: String,
    val value: String,
    val headers: Map<String, String>,
) {
    val key: String get() = ReadingSource.key(sourceKey, ReadingSource.key(chapterKey, value))
}

internal data class MediaLyricsState(
    val key: String? = null,
    val lyrics: LrcLyrics? = null,
    val delayMs: Long = 0,
    val loading: Boolean = false,
    val error: String? = null,
    val offsetError: String? = null,
)

@HiltViewModel
class MediaLyricsViewModel @Inject constructor(
    private val repository: MediaLyricsRepository,
    private val offsets: LyricOffsetStore,
) : ViewModel() {
    private val mutable = MutableStateFlow(MediaLyricsState())
    internal val state = mutable.asStateFlow()
    private var loading: Job? = null
    private val offsetWrites = Mutex()

    // A replaced chapter clears the previous result before any asynchronous reads.
    @Suppress("TooGenericExceptionCaught")
    internal fun load(request: MediaLyricsRequest?) {
        loading?.cancel()
        mutable.value = MediaLyricsState(key = request?.key, loading = request != null)
        if (request == null) return
        loading = viewModelScope.launch {
            try {
                val lyrics = repository.load(request.value, request.chapterKey, request.headers)
                val delay = offsetWrites.withLock { offsets.read(request.key) }
                mutable.value = MediaLyricsState(request.key, lyrics, delay)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                mutable.value = MediaLyricsState(request.key, error = "歌词加载失败或不是 LRC 格式")
            }
        }
    }

    internal fun setDelay(value: Long) {
        val before = mutable.value
        val key = before.key ?: return
        if (before.lyrics == null) return
        val delay = value.coerceIn(-LrcLyrics.MAX_DELAY_MS, LrcLyrics.MAX_DELAY_MS)
        mutable.value = before.copy(delayMs = delay, offsetError = null)
        viewModelScope.launch {
            try {
                offsetWrites.withLock { offsets.save(key, delay) }
            } catch (_: IOException) {
                if (mutable.value.key == key && mutable.value.delayMs == delay) {
                    mutable.value = mutable.value.copy(offsetError = "偏移未能保存，本次播放仍然生效")
                }
            }
        }
    }
}
