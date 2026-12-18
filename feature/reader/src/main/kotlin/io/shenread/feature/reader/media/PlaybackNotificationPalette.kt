package io.shenread.feature.reader.media

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import io.shenread.core.designsystem.theme.resolveShenColors
import io.shenread.core.model.settings.AppAppearance
import java.io.ByteArrayOutputStream

/** Supplies a solid theme color for Android's media artwork palette extraction. */
internal class PlaybackNotificationPalette(private val context: Context) {
    private var appearance = AppAppearance()
    private var color = resolveColor()
    private var png: ByteArray? = null
    var bitmap = swatch(color)
        private set

    fun update(settings: AppAppearance? = null): Boolean {
        if (settings != null) appearance = settings
        val updated = resolveColor()
        if (updated == color) return false
        color = updated
        bitmap = swatch(updated)
        png = null
        return true
    }

    fun encoded(): ByteArray = png ?: ByteArrayOutputStream().let { output ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        output.toByteArray().also { png = it }
    }

    private fun resolveColor(): Int {
        val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val dark = appearance.isDark(mode == Configuration.UI_MODE_NIGHT_YES)
        return resolveShenColors(context, dark, appearance.theme).primary.toArgb()
    }

    private fun swatch(color: Int): Bitmap = createBitmap(SWATCH_SIZE, SWATCH_SIZE).apply { eraseColor(color) }

    private companion object {
        const val SWATCH_SIZE = 128
    }
}
