package io.shenread.app

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.data.source.CookieStore
import io.shenread.core.data.source.SourceBrowserPage
import io.shenread.core.data.source.SourceBrowserRequests
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class SourceBrowserWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test
    fun webpageAwaitNavigationOpensNativeBrowserAndReturnsToCallingJavaScript() {
        hilt.inject()
        initializeTestWorkManager(InstrumentationRegistry.getInstrumentation().targetContext)
        var view: android.webkit.WebView? = null
        var network: io.shenread.core.data.source.SourceWebPageSession? = null
        val returned = java.util.concurrent.atomic.AtomicReference("")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                scenario.onActivity { activity ->
                    val page = android.webkit.WebView(activity).apply { settings.javaScriptEnabled = true }
                    view = page
                    val bridge = activity.sourceWebPages.attach(
                        page,
                        "https://bridge-nav.test/page",
                        "https://bridge-nav.test",
                    )
                    network = bridge
                    page.loadDataWithBaseURL(
                        "https://bridge-nav.test/page",
                        bridge.html(
                            """
                            <html><body><script>(async()=>{try{
                              const result=await java.startBrowserAwait('/verify','网页桥导航验收',false,
                                '<html><body>navigation-result</body></html>');
                              window.bridgeDone=result.body;
                            }catch(e){window.bridgeDone='error:'+e.message;}})();</script></body></html>
                            """.trimIndent(),
                        ),
                        "text/html",
                        "utf-8",
                        null,
                    )
                }
                compose.waitUntil(20_000) { compose.onAllNodesWithText("网页桥导航验收").fetchSemanticsNodes().isNotEmpty() }
                compose.waitUntil(20_000) {
                    runCatching { compose.onNodeWithText("完成").assertIsEnabled() }.isSuccess
                }
                compose.onNode(hasText("完成") and hasClickAction()).performClick()
                compose.waitUntil(10_000) {
                    scenario.onActivity { view?.evaluateJavascript("window.bridgeDone") { returned.set(it) } }
                    returned.get().contains("navigation-result")
                }
                assertTrue(returned.get().contains("navigation-result"))
            } finally {
                scenario.onActivity {
                    network?.close()
                    view?.destroy()
                }
                CookieStore.clear("https://bridge-nav.test")
            }
        }
    }

    @Test
    fun completingVerificationReturnsRenderedPageAndSourceCookies() = runBlocking {
        hilt.inject()
        initializeTestWorkManager(InstrumentationRegistry.getInstrumentation().targetContext)
        val tag = "https://source-browser.test"
        lateinit var requests: SourceBrowserRequests
        lateinit var page: SourceBrowserPage
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    requests = activity.sourceBrowser
                    page = requests.open(
                        "$tag/login",
                        "书源验证验收",
                        "<html><body><p>fixture-ready</p><script>document.cookie='verified=fixture;path=/';</script></body></html>",
                        tag,
                    )
                }
                compose.waitUntil(20_000) { compose.onAllNodesWithText("书源验证验收").fetchSemanticsNodes().isNotEmpty() }
                compose.waitUntil(20_000) {
                    runCatching { compose.onNodeWithText("完成").assertIsEnabled() }.isSuccess
                }
                compose.onNode(hasText("完成") and hasClickAction()).performClick()
                val result = requests.await(page)
                assertNotNull(result)
                assertTrue(result!!.body.contains("fixture-ready"))
                assertTrue(CookieStore.cookieHeader(tag, "$tag/login").contains("verified=fixture"))
            }
        } finally {
            CookieStore.clear(tag)
        }
    }
}
