package io.shenread.feature.reader

import android.graphics.Bitmap
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.settings.*
import io.shenread.core.ui.component.ReaderBackgroundLayer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class ReaderBackgroundRenderingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun paperIsActuallyTexturedAndSwitchingToSolidRemovesTheTexture() {
        var background by mutableStateOf(
            ReaderBackgroundPresets.xuan.copy(opacity = 1f),
        )
        compose.setContent { ReaderBackgroundLayer(background, modifier = Modifier.size(128.dp).testTag("background")) }
        compose.waitUntil(10_000) { distinctPixels() > 2 }
        compose.runOnIdle { background = ReaderBackgroundPresets.white }
        assertEquals(1, distinctPixels())
    }

    @Test fun fitKeepsTheBaseAroundTheImageAndFillCoversIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val image = File.createTempFile("reader-background", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(20, 40, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.RED)
        image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        var background by mutableStateOf(
            ReaderBackgroundPresets.white.copy(imageId = "a".repeat(64), imageMode = ReaderImageMode.FIT, opacity = 1f),
        )
        try {
            compose.setContent {
                ReaderBackgroundLayer(background, image.path, Modifier.size(160.dp, 80.dp).testTag("background"))
            }
            compose.waitUntil(10_000) {
                val pixels = compose.onNodeWithTag("background").captureToImage().toPixelMap()
                pixels[pixels.width / 2, pixels.height / 2].toArgb() == android.graphics.Color.RED
            }
            val fit = compose.onNodeWithTag("background").captureToImage().toPixelMap()
            assertEquals(background.backgroundArgb, fit[2, 2].toArgb())
            compose.runOnIdle { background = background.copy(imageMode = ReaderImageMode.FILL, zoom = 2f) }
            val fill = compose.onNodeWithTag("background").captureToImage().toPixelMap()
            assertEquals(android.graphics.Color.RED, fill[2, 2].toArgb())
        } finally {
            image.delete()
        }
    }

    private fun distinctPixels(): Int {
        val pixels = compose.onNodeWithTag("background").captureToImage().toPixelMap()
        return (0 until pixels.width step 3).flatMap { x ->
            (0 until pixels.height step 3).map { y -> pixels[x, y].toArgb() }
        }.toSet().size
    }
}
