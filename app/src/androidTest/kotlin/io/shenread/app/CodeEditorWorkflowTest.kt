package io.shenread.app

import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.editor.CodeEditorField
import io.shenread.core.editor.EditorLanguage
import org.hamcrest.Matcher
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

@HiltAndroidTest
class CodeEditorWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Before fun initializeWork() {
        initializeTestWorkManager(InstrumentationRegistry.getInstrumentation().targetContext)
    }

    @Test fun offlineEditorRoundTripsFiveMiBWithEmojiAndSupportsUndo() {
        hilt.inject()
        val original = "a".repeat(32767) + "😀中文" + "x".repeat(5 * 1024 * 1024)
        val saved = AtomicReference<String?>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    ShenReadTheme {
                        CodeEditorField(original, { saved.set(it) }, "长文本验收", language = EditorLanguage.TEXT)
                    }
                }
            }
            compose.onNodeWithText("编辑 · 文本").performClick()
            awaitReady()
            evaluate("window.editorApi.command('insert','中文😀')")
            evaluate("window.editorApi.command('undo')")
            compose.onNodeWithText("保存修改").performClick()
            compose.waitUntil(30000) { saved.get() != null }
            assertEquals(original, saved.get())
        }
    }

    @Test fun jsonFormattingDiagnosticsAndExplicitApplyPreserveTheForm() {
        hilt.inject()
        val value = mutableStateOf("{\"中文\":1}")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    ShenReadTheme {
                        CodeEditorField(value.value, { value.value = it }, "JSON 验收", language = EditorLanguage.JSON)
                    }
                }
            }
            compose.onNodeWithText("编辑 · JSON").performClick()
            awaitReady()
            evaluate("window.editorApi.command('format')")
            assertEquals("{\"中文\":1}", value.value)
            val formatted = AtomicReference(false)
            compose.waitUntil(10000) {
                evaluate("document.querySelectorAll('.cm-line').length > 1") { formatted.set(it == "true") }
                formatted.get()
            }
            capture("editor-json.png")
            compose.onNodeWithText("保存修改").performClick()
            compose.waitUntil(10000) { value.value.contains('\n') }
            assertEquals(1, JSONObject(value.value).getInt("中文"))
            compose.onNodeWithText("编辑 · JSON").performClick()
            awaitReady()
            evaluate("window.editorApi.command('insert','!')")
            compose.waitUntil(10000) {
                compose.onAllNodesWithText("未保存修改").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("取消", useUnmergedTree = true).performClick()
            compose.onNodeWithText("放弃", useUnmergedTree = true).performClick()
            assertEquals(1, JSONObject(value.value).getInt("中文"))
        }
    }

    @Test
    @SpecialDeviceTest
    fun realPinyinCompositionCanBeEditedAndCommitted() {
        hilt.inject()
        val saved = AtomicReference<String?>()
        val line = "abcdefghijklmnopqrstuvwxyz0123456789".repeat(2) + "\n"
        val large = buildString {
            append("测试\n")
            while (length < 5 * 1024 * 1024) append(line)
        }.take(5 * 1024 * 1024)
        val method = "org.fcitx.fcitx5.android/.input.FcitxInputMethodService"
        val original = shell("settings get secure default_input_method").trim()
        val enabled = shell("ime list -s").contains(method)
        org.junit.Assume.assumeTrue(
            "Requires Fcitx5 with Composing pinyin enabled",
            shell("ime list -a -s").contains(method),
        )
        shell("ime enable $method")
        shell("ime set $method")
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val service = automation.serviceInfo
        val flags = service.flags
        service.flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = service
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ShenReadTheme {
                            CodeEditorField(large, { saved.set(it) }, "预编辑验收", language = EditorLanguage.TEXT)
                        }
                    }
                }
                compose.onNodeWithText("编辑 · 文本").performClick()
                awaitReady()
                onView(isAssignableFrom(WebView::class.java)).perform(click())
                evaluate("window.editorApi.command('focus')")
                compose.waitUntil(10000) { keyboardNode("n") != null }
                keyboardNode("English")?.let { english ->
                    val bounds = android.graphics.Rect().also(english::getBoundsInScreen)
                    val context = InstrumentationRegistry.getInstrumentation().targetContext
                    val width = context.resources.displayMetrics.widthPixels
                    tap(
                        width * 0.3f,
                        bounds.centerY().toFloat(),
                    )
                }
                for (text in listOf("n", "i", "h", "a", "o")) tapKeyboard(text)
                val m = android.graphics.Rect().also { requireNotNull(keyboardNode("m")).getBoundsInScreen(it) }
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                tap(context.resources.displayMetrics.widthPixels * 0.95f, m.exactCenterY())
                tapKeyboard("o")
                capture("editor-pinyin.png")
                val composing = AtomicReference(false)
                compose.waitUntil(10000) {
                    evaluate("window.editorApi.state().composing") { composing.set(it == "true") }
                    composing.get()
                }
                assertEquals(null, saved.get())
                tapKeyboard("你好")
                compose.waitUntil(10000) {
                    evaluate("window.editorApi.state().composing") { composing.set(it == "true") }
                    !composing.get()
                }
                compose.onNodeWithText("保存修改").performClick()
                compose.waitUntil(10000) { saved.get() != null }
                assertTrue(saved.get().orEmpty().contains("你好"))
                assertTrue(saved.get().orEmpty().contains("测试"))
                assertTrue(!saved.get().orEmpty().contains("nihao"))
            }
        } finally {
            shell("ime set $original")
            if (!enabled) shell("ime disable $method")
            service.flags = flags
            automation.serviceInfo = service
        }
    }

    private fun awaitReady() {
        val ready = AtomicReference(false)
        compose.waitUntil(30000) {
            evaluate("!!document.querySelector('.cm-content')") { ready.set(it == "true") }
            ready.get()
        }
    }

    private fun evaluate(script: String, result: (String) -> Unit = {}) {
        withWeb { it.evaluateJavascript(script, result) }
    }

    private fun withWeb(action: (WebView) -> Unit) {
        onView(isAssignableFrom(WebView::class.java)).inRoot(isDialog()).perform(object : ViewAction {
            override fun getConstraints(): Matcher<View> = isAssignableFrom(WebView::class.java)
            override fun getDescription() = "检查实际离线代码编辑器"
            override fun perform(uiController: UiController, view: View) {
                assertTrue(view is WebView)
                action(view as WebView)
                uiController.loopMainThreadUntilIdle()
            }
        })
    }

    private fun shell(command: String): String = InstrumentationRegistry.getInstrumentation().uiAutomation
        .executeShellCommand(command).use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }

    private fun keyboardNode(text: String): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.text?.toString() == text) return node
            for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
            return null
        }
        return InstrumentationRegistry.getInstrumentation().uiAutomation.windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .firstNotNullOfOrNull { find(it.root) }
    }

    private fun tapKeyboard(text: String) {
        compose.waitUntil(10000) { keyboardNode(text) != null }
        val bounds = android.graphics.Rect().also { requireNotNull(keyboardNode(text)).getBoundsInScreen(it) }
        tap(bounds.exactCenterX(), bounds.exactCenterY())
    }

    private fun tap(x: Float, y: Float) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val time = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            if (action == MotionEvent.ACTION_UP) Thread.sleep(50)
            val event = MotionEvent.obtain(time, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            automation.injectInputEvent(event, true)
            event.recycle()
        }
        Thread.sleep(80)
    }

    private fun capture(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(100, 5000)
        Thread.sleep(250)
        val webBounds = android.graphics.Rect()
        withWeb { it.getGlobalVisibleRect(webBounds) }
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        val painted = mutableSetOf<Int>()
        for (y in (webBounds.top + 8).coerceAtLeast(
            0,
        ) until minOf(webBounds.top + 300, bitmap.height, webBounds.bottom)) {
            for (x in webBounds.left.coerceAtLeast(0) until minOf(webBounds.right, bitmap.width) step 2) {
                painted += bitmap.getPixel(x, y)
            }
        }
        assertTrue("Editor text must be painted, not just present in the DOM", painted.size > 10)
        val file = java.io.File(context.getExternalFilesDir(null), name)
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        for (command in listOf(
            "mkdir -p /data/local/tmp/shenread-editor-captures",
            "cp ${file.absolutePath} /data/local/tmp/shenread-editor-captures/$name",
        )) {
            instrumentation.uiAutomation.executeShellCommand(command).use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
            }
        }
    }
}
