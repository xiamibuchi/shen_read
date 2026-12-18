package io.shenread.feature.source

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SourceQrImagesTest {
    @Test fun savedImageDecodesTheExactChineseSourceWithoutNetwork() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val text = """{"bookSourceUrl":"https://qr.test","bookSourceName":"二维码离线验收"}"""
        val file = File(context.cacheDir, "qr-test-${UUID.randomUUID()}.png")
        val bitmap = SourceQrImages.bitmap(text)
        try {
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertEquals(listOf(text), SourceQrImages.decode(context, Uri.fromFile(file)))
        } finally {
            bitmap.recycle()
            file.delete()
        }
    }
}
