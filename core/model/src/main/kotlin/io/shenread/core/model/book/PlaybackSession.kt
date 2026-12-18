package io.shenread.core.model.book

enum class PlaybackKind { MEDIA, SPEECH }
const val DEFAULT_MEDIA_ASPECT_RATIO = 16f / 9f
const val MIN_MEDIA_SPEED = .5f
const val MAX_MEDIA_SPEED = 3f

/** Time and text progress stay distinct even when they use the same controls. */
data class PlaybackSession(
    val kind: PlaybackKind? = null,
    val contentId: String? = null,
    val sourceKey: String? = null,
    val title: String = "",
    val subtitle: String = "",
    val chapter: Int = 0,
    val playing: Boolean = false,
    val loading: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val textFraction: Float? = null,
    val speed: Float = 1f,
    val seekable: Boolean = false,
    val live: Boolean = false,
    val video: Boolean = false,
    val videoAspectRatio: Float = DEFAULT_MEDIA_ASPECT_RATIO,
    val audioOnly: Boolean = false,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    val remainingSeconds: Long = 0,
    val stopAtEnd: Boolean = false,
    val error: String? = null,
    val backgroundPlayback: Boolean = false,
    val artworkUrl: String? = null,
)

sealed interface PlaybackCommand {
    data object Play : PlaybackCommand
    data object Pause : PlaybackCommand
    data object Stop : PlaybackCommand
    data object Previous : PlaybackCommand
    data object Next : PlaybackCommand
    data object PreviousSentence : PlaybackCommand
    data object NextSentence : PlaybackCommand
    data class Seek(val positionMs: Long) : PlaybackCommand
    data class SeekText(val fraction: Float) : PlaybackCommand
    data class Speed(val value: Float) : PlaybackCommand
    data class Timer(val minutes: Int) : PlaybackCommand
    data class AudioOnly(val enabled: Boolean) : PlaybackCommand
    data class Background(val enabled: Boolean) : PlaybackCommand
}
