package io.shenread.feature.reader

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.book.LocalPage
import io.shenread.core.model.book.LocalPageFormat
import io.shenread.core.model.settings.ReaderBackgroundPresets
import io.shenread.core.pdf.PdfPageSurface
import io.shenread.core.ui.component.ReaderBackgroundLayer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

class ReaderFixedBackgroundTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pdfPageStaysWhiteWhileTheLetterboxShowsTheSelectedReaderBackground() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("appearance-page", ".pdf", context.cacheDir)
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(200, 100, 1).create())
            page.canvas.drawColor(Color.WHITE)
            page.canvas.drawRect(10f, 10f, 190f, 90f, Paint().apply { color = Color.BLUE })
            document.finishPage(page)
            source.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        var background by mutableStateOf(ReaderBackgroundPresets.green)
        try {
            compose.setContent {
                MaterialTheme {
                    Box(Modifier.size(200.dp, 320.dp).testTag("fixed-background")) {
                        ReaderBackgroundLayer(background, modifier = Modifier.matchParentSize())
                        PdfPageSurface(
                            source.path,
                            LocalPage("pdf-page:0", 0, 1, "appearance", LocalPageFormat.PDF),
                            null,
                            {},
                            Modifier.matchParentSize(),
                        )
                    }
                }
            }
            compose.waitUntil(15_000) {
                val pixels = compose.onNodeWithTag("fixed-background").captureToImage().toPixelMap()
                pixels[pixels.width / 2, pixels.height / 2].toArgb() == Color.BLUE
            }
            val pixels = compose.onNodeWithTag("fixed-background").captureToImage().toPixelMap()
            assertEquals(background.backgroundArgb, pixels[pixels.width / 2, 3].toArgb())
            assertEquals(Color.WHITE, pixels[3, pixels.height / 2].toArgb())
            compose.runOnIdle { background = ReaderBackgroundPresets.night }
            val night = compose.onNodeWithTag("fixed-background").captureToImage().toPixelMap()
            assertEquals(background.backgroundArgb, night[night.width / 2, 3].toArgb())
            assertEquals(Color.WHITE, night[3, night.height / 2].toArgb())
            assertEquals(Color.BLUE, night[night.width / 2, night.height / 2].toArgb())
        } finally {
            source.delete()
        }
    }
}
