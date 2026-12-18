package io.shenread.app

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Opt-in fixture for browser acceptance against the real Android repositories, never a mocked HTTP backend. */
@HiltAndroidTest
@SpecialDeviceTest
class LanBrowserSeedTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Test fun seedClearlyNamedAcceptanceBooks() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, LanReadingDependencies::class.java)
        val txt = File(context.cacheDir, "局域网网页验收.txt").apply {
            writeText("第一章 网页接续\n这是 Android 真实书库中的局域网验收图书。\n电脑阅读位置可以保存并回手机接续。\n".repeat(30))
        }
        val text = deps.positions().prepare(Uri.fromFile(txt).toString())
        val textId = deps.positions().commit(text.token, null).bookId
        val epub = epubFixture(File(context.cacheDir, "局域网图文验收.epub"), "局域网图文验收", paragraphCount = 12)
        val publication = deps.publications().prepare(Uri.fromFile(epub).toString())
        val epubId = deps.publications().commit(publication, null).bookId
        File(context.cacheDir, "lan-browser-seed.json").writeText(
            JSONObject()
                .put("textId", textId.value).put("epubId", epubId.value).toString(),
        )
        txt.delete()
        epub.delete()
        Unit
    }
}
