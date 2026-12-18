package io.shenread.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.session.MediaController
import android.media.session.MediaSession
import androidx.compose.ui.graphics.toArgb
import io.shenread.core.designsystem.theme.resolveShenColors

internal fun activePlaybackNotification(context: Context, channel: String): MediaController? {
    val notification = context.getSystemService(NotificationManager::class.java).activeNotifications
        .firstOrNull { it.notification.channelId == channel }?.notification ?: return null
    val token = androidx.core.os.BundleCompat.getParcelable(
        notification.extras,
        Notification.EXTRA_MEDIA_SESSION,
        MediaSession.Token::class.java,
    ) ?: return null
    return MediaController(context, token)
}

internal fun Bitmap?.matchesPlaybackTheme(context: Context, dynamicColor: Boolean): Boolean {
    if (this == null) return false
    val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    val color = resolveShenColors(context, mode == Configuration.UI_MODE_NIGHT_YES, dynamicColor).primary.toArgb()
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    return pixels.all { it == color }
}
