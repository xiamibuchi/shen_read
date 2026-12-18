package io.shenread.feature.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.ChapterContent
import io.shenread.feature.reader.danmaku.DanmakuItem
import io.shenread.feature.reader.danmaku.DanmakuParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Stable
internal class VideoScreenState(val context: Context) {
    var controlsVisible by mutableStateOf(false)
    var danmakuVisible by mutableStateOf(true)
    var hasDanmaku by mutableStateOf(false)
    var danmakuOpacity by mutableFloatStateOf(DEFAULT_OPACITY)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)
    var aspect by mutableFloatStateOf(DEFAULT_VIDEO_ASPECT)
    var episodeSwitching by mutableStateOf(false)
    var seekPreview by mutableStateOf<Long?>(null)
    var gestureFeedback by mutableStateOf<String?>(null)
    private val activity = context.findVideoActivity()
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var brightness = activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0f } ?: DEFAULT_BRIGHTNESS
    private var speedBeforeBoost: Float? = null

    fun togglePlayback(player: Player?) {
        if (playing) player?.pause() else player?.play()
    }
    fun boostPlayback(player: Player?, boost: Boolean) {
        if (boost) {
            speedBeforeBoost = player?.playbackParameters?.speed ?: speed
            player?.setPlaybackSpeed(BOOST_SPEED)
            gestureFeedback = "2× 倍速"
        } else {
            speedBeforeBoost?.let { player?.setPlaybackSpeed(it) }
            speedBeforeBoost = null
            gestureFeedback = null
        }
    }
    fun adjustBrightness(delta: Float) {
        brightness = (brightness + delta).coerceIn(MIN_BRIGHTNESS, 1f)
        activity?.window?.attributes = activity.window.attributes.apply { screenBrightness = brightness }
        gestureFeedback = "亮度 ${(brightness * PERCENT).roundToInt()}%"
    }
    fun adjustVolume(delta: Float) {
        val manager = audioManager ?: return
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val current = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        manager.setStreamVolume(AudioManager.STREAM_MUSIC, (current + (delta * max).roundToInt()).coerceIn(0, max), 0)
        gestureFeedback = "音量 ${manager.getStreamVolume(AudioManager.STREAM_MUSIC) * PERCENT / max.coerceAtLeast(1)}%"
    }
    private companion object {
        const val DEFAULT_OPACITY = .5f
        const val DEFAULT_BRIGHTNESS = .5f
        const val MIN_BRIGHTNESS = .05f
        const val BOOST_SPEED = 2f
        const val PERCENT = 100
    }
}

@Composable
internal fun rememberVideoScreenState(
    player: Player?,
    content: ChapterContent,
    viewModel: ReaderViewModel,
): VideoScreenState {
    val context = LocalContext.current
    val state = remember(context) { VideoScreenState(context) }
    LaunchedEffect(content.chapter.index) { state.episodeSwitching = false }
    LaunchedEffect(state.gestureFeedback, state.seekPreview) {
        if (state.gestureFeedback != null || state.seekPreview != null) {
            delay(FEEDBACK_MILLIS)
            state.gestureFeedback = null
            state.seekPreview = null
        }
    }
    LaunchedEffect(player) {
        state.aspect = DEFAULT_VIDEO_ASPECT
        while (true) {
            state.position = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
            state.duration = player?.duration?.coerceAtLeast(0L) ?: 0L
            state.playing = player?.isPlaying == true
            state.speed = player?.playbackParameters?.speed ?: 1f
            delay(PLAYBACK_POLL_MILLIS)
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                item?.mediaId?.toIntOrNull()?.let(viewModel::onJumpToChapter)
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    state.aspect =
                        (videoSize.width.toFloat() / videoSize.height).coerceIn(MIN_VIDEO_ASPECT, MAX_VIDEO_ASPECT)
                }
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    return state
}

@Composable
internal fun rememberVideoDanmaku(content: ChapterContent): List<DanmakuItem> {
    val source = (content.body as? ChapterBody.Media)?.danmaku
    var items by remember { mutableStateOf(emptyList<DanmakuItem>()) }
    LaunchedEffect(source) {
        items =
            withContext(Dispatchers.Default) {
                source?.takeUnless(String::isBlank)?.let(DanmakuParser::parse).orEmpty()
            }
    }
    return items
}

private fun Context.findVideoActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findVideoActivity()
    else -> null
}

private const val FEEDBACK_MILLIS = 900L
private const val PLAYBACK_POLL_MILLIS = 250L
private const val MIN_VIDEO_ASPECT = .25f
private const val MAX_VIDEO_ASPECT = 4f
