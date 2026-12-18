package io.shenread.app

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.LocalPublicationPreview
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Optional upstream interoperability probes. No third-party books are bundled or downloaded by tests. */
@HiltAndroidTest
@SpecialDeviceTest
class MobiExternalSamplesTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Test fun ncx() = checkSample("sample-ncx.mobi")

    @Test fun unicodeHuffCdic() = checkSample("sample-unicode-huffdic.mobi")

    @Test fun kf8WithEmbeddedFont() = checkSample("sample-obfuscated-fonts.mobi")

    private fun checkSample(name: String) = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mobiExternalSamples") == "true")
        hilt.inject()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val deps = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java)
        val file = File(context.cacheDir, name)
        try {
            val descriptor = instrumentation.uiAutomation.executeShellCommand(
                "cat /sdcard/Download/legado-mobi-probes/$name",
            )
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            assertTrue("Missing separately provided probe: $name", file.length() > 0)
            val preview = deps.publications().prepare(Uri.fromFile(file).toString()) as LocalPublicationPreview.Epub
            try {
                assertEquals("mobi", preview.format)
                assertTrue(preview.title.isNotBlank())
                assertTrue(preview.resourceCount > 0)
            } finally {
                deps.publications().discard(preview)
            }
        } finally {
            file.delete()
        }
    }
}
