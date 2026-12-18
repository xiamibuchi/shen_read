package io.shenread.feature.reader.aloud

import android.app.*
import android.content.*
import android.media.*
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import io.shenread.core.common.share.PendingReadAloud
import io.shenread.feature.reader.media.PlaybackNotificationPalette

/** System controls adapt commands to the same controller used by the reader screen. */
internal class ReadAloudMedia(
    private val service: Service,
    private val command: (String) -> Unit,
    private val interruption: (Boolean, String) -> Unit,
    private val restored: () -> Unit,
    private val onPublish: (ReadAloudState) -> Unit = {},
    private val ownsPlayback: () -> Boolean = { true },
) : ReadAloudPlatform {
    private val audio = service.getSystemService(AudioManager::class.java)
    private val notifications = service.getSystemService(NotificationManager::class.java)
    private val session = MediaSession(service, "ShenReadReadAloud")
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val mediaKeys = MediaKeyActivation(attributes)
    private var focusHeld = false
    private var activateMediaKeys = true
    private var lastPublished: ReadAloudState? = null
    private val palette = PlaybackNotificationPalette(service)
    private var workId: String? = null
    private var workTitle: String? = null
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change ->
            focusHeld = change == AudioManager.AUDIOFOCUS_GAIN
            activateMediaKeys = true
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> restored()

                AudioManager.AUDIOFOCUS_LOSS -> interruption(false, "音频已被其他应用接管，点继续恢复朗读")

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                -> interruption(true, "音频暂时中断，等待恢复")
            }
        }, Handler(Looper.getMainLooper())).build()
    private val wake = service.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "shenread:read-aloud").apply { setReferenceCounted(false) }
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                interruption(false, "耳机已断开，已暂停朗读")
            }
        }
    }

    init {
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "听书", NotificationManager.IMPORTANCE_LOW))
        session.setPlaybackToLocal(attributes)
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = command(ReadAloudService.RESUME)
            override fun onPause() = command(ReadAloudService.PAUSE)
            override fun onStop() = command(ReadAloudService.STOP)
            override fun onSkipToPrevious() = command(ReadAloudService.PREVIOUS_SENTENCE)
            override fun onSkipToNext() = command(ReadAloudService.NEXT_SENTENCE)
            override fun onCustomAction(action: String, extras: android.os.Bundle?) {
                if (action == ReadAloudService.STOP) command(action)
            }
        })
        ContextCompat.registerReceiver(
            service,
            noisy,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_EXPORTED,
        )
        service.startForeground(NOTIFICATION, notification(ReadAloudState()))
    }

    override fun requestFocus(): Boolean {
        if (!ownsPlayback()) return false
        if (!focusHeld) focusHeld = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (focusHeld && activateMediaKeys) {
            mediaKeys.play()
            activateMediaKeys = false
        }
        return focusHeld
    }

    override fun abandonFocus() {
        audio.abandonAudioFocusRequest(focus)
        focusHeld = false
        activateMediaKeys = true
        mediaKeys.close()
    }

    override fun publish(state: ReadAloudState) {
        ReadAloudStateHolder.update { state }
        onPublish(state)
        if (state.isPlaying && !wake.isHeld) wake.acquire(WAKE_TIMEOUT)
        if (!state.isPlaying && wake.isHeld) wake.release()
        val controls = state.copy(locator = null, paragraphIndex = 0, paragraphCount = 0, sleepRemainingSeconds = 0)
        if (controls == lastPublished) return
        updateNotification(controls)
    }

    fun showWork(id: String, title: String?) {
        workId = id
        workTitle = title
        lastPublished?.takeIf { it.bookId == id }?.let(::updateNotification)
    }

    fun updatePalette(appearance: io.shenread.core.model.settings.AppAppearance? = null) {
        if (palette.update(appearance)) lastPublished?.let(::updateNotification)
    }

    private fun updateNotification(state: ReadAloudState) {
        lastPublished = state
        val active = state.bookId != null || state.isPreview
        session.isActive = active && ownsPlayback()
        val playback = when {
            state.isLoading -> PlaybackState.STATE_BUFFERING
            state.isPlaying -> PlaybackState.STATE_PLAYING
            state.isPaused -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                )
                .addCustomAction(ReadAloudService.STOP, "停止朗读", android.R.drawable.ic_menu_close_clear_cancel)
                .setState(playback, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build(),
        )
        val display = presentation(state)
        session.setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, display.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, display.subtitle)
                .putBitmap(MediaMetadata.METADATA_KEY_ART, palette.bitmap)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, palette.bitmap).build(),
        )
        notifications.notify(NOTIFICATION, notification(state, display))
    }

    private data class Presentation(val title: String, val subtitle: String?)

    private fun presentation(state: ReadAloudState): Presentation {
        val current = workTitle.takeIf { workId == state.bookId }
        val title = if (state.isPreview) "声音试听" else current ?: state.chapterTitle.ifBlank { "听书" }
        val subtitle = state.chapterTitle.takeUnless { state.isPreview || it.isBlank() || it == title }
        return Presentation(title, subtitle)
    }

    private fun notification(state: ReadAloudState, display: Presentation = presentation(state)): Notification {
        val playing = state.isPlaying
        val intent = service.packageManager.getLaunchIntentForPackage(service.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            ?.putExtra(PendingReadAloud.EXTRA_BOOK, state.bookId)
        val builder = Notification.Builder(service, CHANNEL)
            .setContentTitle(display.title)
            .setContentText(state.error ?: state.notice ?: display.subtitle ?: if (playing) "正在朗读" else "已暂停")
            .setLargeIcon(palette.bitmap)
            .setSmallIcon(android.R.drawable.ic_media_play).setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC).setOnlyAlertOnce(true).setOngoing(playing)
            .setStyle(
                Notification.MediaStyle().setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )
            .addAction(action("上一句", ReadAloudService.PREVIOUS_SENTENCE, android.R.drawable.ic_media_previous))
            .addAction(
                action(
                    if (playing) "暂停" else "继续",
                    if (playing) ReadAloudService.PAUSE else ReadAloudService.RESUME,
                    if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                ),
            )
            .addAction(action("下一句", ReadAloudService.NEXT_SENTENCE, android.R.drawable.ic_media_next))
            .addAction(action("停止朗读", ReadAloudService.STOP, android.R.drawable.ic_menu_close_clear_cancel))
            .setDeleteIntent(pending(ReadAloudService.STOP))
        if (intent != null) {
            val activity = PendingIntent.getActivity(
                service,
                0,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            session.setSessionActivity(activity)
            builder.setContentIntent(activity)
        }
        return builder.build()
    }

    private fun action(label: String, action: String, icon: Int): Notification.Action = Notification.Action.Builder(
        android.graphics.drawable.Icon.createWithResource(service, icon),
        label,
        pending(action),
    ).build()
    private fun pending(action: String): PendingIntent = PendingIntent.getForegroundService(
        service,
        action.hashCode(),
        Intent(service, ReadAloudService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    override fun finished() {
        service.stopSelf()
    }

    fun close() {
        abandonFocus()
        if (wake.isHeld) wake.release()
        service.unregisterReceiver(noisy)
        session.release()
        service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
    }

    private companion object {
        const val CHANNEL = "read_aloud"
        const val NOTIFICATION = 1001
        const val WAKE_TIMEOUT = 10 * 60 * 1000L
    }
}
