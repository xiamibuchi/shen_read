@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.app

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import java.io.File
import java.io.FileInputStream

/** A desktop icon sends MAIN + LAUNCHER + NEW_TASK/RESET_TASK, not REORDER_TO_FRONT. */
internal fun ContinuousReadingWorkflowTest.verifyDesktopReaderReentry(
    format: String,
    effect: ReaderPageTurnEffect,
    componentLaunch: Boolean = true,
) = workflow(format, long = true, componentLaunch = componentLaunch) { deps, id, settings, scenario ->
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val reports = JSONArray()
    var original: MainActivity? = null
    var success = false
    fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    fun resumed(): MainActivity? = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().singleOrNull()
    fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        FileInputStream(it.fileDescriptor).bufferedReader().use { reader -> reader.readText() }
    }
    fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (at in 0 until view.childCount) yieldAll(descendants(view.getChildAt(at)))
    }
    fun ready(): Boolean {
        if (format == "epub" && effect == ReaderPageTurnEffect.SCROLL) {
            return compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
        }
        var prepared = false
        main {
            val host = resumed() ?: return@main
            val paper = descendants(host.window.decorView).firstOrNull {
                it.javaClass.simpleName == if (format == "epub") "EpubPageTurnHost" else "PaginatedTextView"
            } ?: return@main
            fun field(name: String) = paper.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(paper)
            prepared = if (format == "epub") field("layoutReady") == true else field("isPaginating") == false
        }
        return prepared
    }
    try {
        settings.update(ReaderSettings(pageTurnEffect = effect, textSizeSp = 22f, useDefaultTextSize = false))
        compose.waitUntil(30_000) { ready() }
        showContinuousChrome(scenario)
        compose.onNodeWithText("下一章").performClick()
        if (compose.onAllNodesWithTag("reader-menu-dismiss").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithTag("reader-menu-dismiss").performClick()
        }
        compose.waitUntil(20_000) {
            ready() && kotlinx.coroutines.runBlocking {
                deps.positions().position(id)?.let { it.offset > 0 || (it.epub?.progression ?: 0.0) > 0 } == true
            }
        }
        val saved = requireNotNull(deps.positions().position(id))
        var task = -1
        var webIds = emptyList<Int>()
        scenario.onActivity {
            original = it
            task = it.taskId
            webIds = readerWorkflowWebViews(it.window.decorView).map(System::identityHashCode).toList()
        }
        repeat(3) { cycle ->
            shell("input keyevent KEYCODE_HOME")
            val until = SystemClock.uptimeMillis() + 10_000
            while (scenario.state != Lifecycle.State.CREATED &&
                SystemClock.uptimeMillis() < until
            ) {
                SystemClock.sleep(25)
            }
            assertEquals("必须实际进入后台", Lifecycle.State.CREATED, scenario.state)
            val receipt = shell(
                "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
                    "-f 0x10200000 -n ${instrumentation.targetContext.packageName}/io.shenread.app.MainActivity",
            )
            compose.waitUntil(10_000) {
                var active = false
                main { active = resumed() != null }
                active
            }
            var same = false
            var currentTask = -1
            var activeIdentity = 0
            var currentWebIds = emptyList<Int>()
            main {
                val host = requireNotNull(resumed())
                same = host === original
                activeIdentity = System.identityHashCode(host)
                currentTask = host.taskId
                currentWebIds = readerWorkflowWebViews(host.window.decorView).map(System::identityHashCode).toList()
            }
            reports.put(
                JSONObject().put("cycle", cycle).put("sameActivity", same).put("taskId", currentTask)
                    .put("originalActivity", System.identityHashCode(original)).put("activeActivity", activeIdentity)
                    .put("launchReceipt", receipt).put("sameWebViews", webIds == currentWebIds),
            )
            assertTrue("桌面图标必须恢复原阅读 Activity，不能新开书架：$receipt", same)
            assertEquals(task, currentTask)
            compose.waitUntil(20_000) { ready() }
            assertEquals("后台返回不得重建正文 WebView", webIds, currentWebIds)
            assertEquals("后台返回不得丢失阅读位置", saved, deps.positions().position(id))
            // It must still be usable after being resumed, not merely display a retained frame.
            showContinuousChrome(scenario)
            compose.onNodeWithText("下一章").assertExists()
            compose.onNodeWithTag("reader-menu-dismiss").performClick()
        }
        success = true
    } finally {
        File(
            instrumentation.targetContext.cacheDir,
            "desktop-reentry-$format-${effect.name}-${if (componentLaunch) "component" else "launcher"}.json",
        )
            .writeText(
                JSONObject().put(
                    "success",
                    success,
                ).put("componentLaunch", componentLaunch).put("cycles", reports).toString(2),
            )
        // On the failing baseline the launcher creates extra Activities outside Scenario.
        // Finish only those created in this instrumentation process so cleanup can restore settings.
        main {
            listOf(Stage.RESUMED, Stage.STARTED, Stage.PAUSED, Stage.STOPPED, Stage.CREATED)
                .flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }
                .filterIsInstance<MainActivity>().distinct().filter { it !== original }.forEach { it.finish() }
        }
    }
}
