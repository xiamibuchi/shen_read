package io.shenread.feature.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

internal data class ReaderOrientation(val landscape: Boolean, val toggle: () -> Unit)
internal val LocalReaderOrientation = compositionLocalOf<ReaderOrientation?> { null }

/** The lock belongs to reading; retain it across recreation and restore it when leaving. */
@Composable
internal fun rememberReaderOrientation(beforeRotate: () -> Unit): ReaderOrientation? {
    val context = LocalContext.current
    val activity = remember(context) { context.readerActivity() } ?: return null
    val original = rememberSaveable { activity.requestedOrientation }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    DisposableEffect(activity) {
        onDispose {
            if (!activity.isChangingConfigurations && activity.requestedOrientation != original) {
                activity.requestedOrientation = original
            }
        }
    }
    return ReaderOrientation(landscape) {
        beforeRotate()
        activity.requestedOrientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }
}

private fun Context.readerActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.readerActivity()
    else -> null
}
