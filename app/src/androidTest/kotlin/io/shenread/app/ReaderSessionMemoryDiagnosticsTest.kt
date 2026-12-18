@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.epub.*
import io.shenread.core.model.settings.*
import io.shenread.core.ui.component.rememberReaderBackgroundPainter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/** A test-only retained surface. Normal reader navigation/lifetimes are not changed. */
@HiltAndroidTest
@SpecialDeviceTest
class ReaderSessionMemoryDiagnosticsTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val folder get() = File(instrumentation.targetContext.cacheDir, "reader-session-memory").apply { mkdirs() }

    @Test fun quantifyOnePausedSessionAgainstItsReleasedState() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("diagnoseSessionMemory") == "true")
        wakeReaderTestDevice()
        hilt.inject()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val appearance = EntryPointAccessors.fromApplication(context, ReaderAppearanceWorkflowDependencies::class.java)
        val original = appearance.settings().settings.first()
        val books = deps.books().observeBookshelf().first().mapNotNull { book ->
            deps.publications().epub(book.id)?.takeIf {
                it.format == "epub"
            }?.let { Triple(book.id, it, book.totalChapterCount) }
        }.take(2)
        assumeTrue(books.isNotEmpty())
        val saved = books.associate { it.first to deps.positions().position(it.first) }
        val font = withContext(Dispatchers.IO) { appearance.assets().fontFile(original.fontId) }
        val background =
            withContext(Dispatchers.IO) { original.resolvedBackground().imageId?.let(appearance.assets()::imageFile) }
        val reports = JSONArray()
        var active by mutableStateOf<EpubSession?>(null)
        var visible by mutableStateOf(true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { host ->
                    host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    host.setContent {
                        MaterialTheme {
                            val settings = original.copy(pageTurnEffect = ReaderPageTurnEffect.COVER)
                                .forReaderWindow(LocalConfiguration.current.smallestScreenWidthDp)
                            val paper = rememberReaderBackgroundPainter(settings.resolvedBackground(), background?.path)
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                                active?.let { session ->
                                    EpubSurface(
                                        session,
                                        saved[
                                            books.firstOrNull {
                                                it.second.path == currentPath
                                            }?.first,
                                        ]?.epub,
                                        settings,
                                        {},
                                        Modifier.fillMaxSize().alpha(if (visible) 1f else 0f),
                                        resources = EpubAppearanceResources(font, background),
                                        pageBackground = paper,
                                        preparePages = visible,
                                    )
                                }
                                if (!visible || active == null) Text("书架 · 内存测量")
                            }
                        }
                    }
                }
                for ((bookIndex, book) in books.withIndex()) {
                    val (_, source, chapters) = book
                    currentPath = source.path
                    repeat(3) { at ->
                        val prefix = "$bookIndex-$at"
                        val row = JSONObject().put("chapters", chapters).put("iteration", at)
                        row.put("before", snapshot("$prefix-before"))
                        val session = withContext(Dispatchers.IO) {
                            EpubEngines.create(context).open(source.path, revision = source.revision)
                        }
                        try {
                            activity.onActivity {
                                visible = true
                                active = session
                            }
                            compose.waitUntil(30_000) {
                                var ready = false
                                activity.onActivity { host ->
                                    ready = descendants(host.window.decorView).any {
                                        it.javaClass.simpleName == "EpubPageTurnHost" &&
                                            field(it, "layoutReady") == true
                                    }
                                }
                                ready
                            }
                            SystemClock.sleep(2200)
                            activity.onActivity { host ->
                                descendants(host.window.decorView).first {
                                    it.javaClass.simpleName == "EpubPageTurnHost"
                                }
                                    .let {
                                        it.javaClass.getMethod(
                                            "setPagePreparationEnabled",
                                            Boolean::class.javaPrimitiveType,
                                        ).invoke(it, false)
                                    }
                            }
                            compose.waitUntil(10_000) {
                                var stable = false
                                activity.onActivity { host ->
                                    descendants(host.window.decorView).firstOrNull {
                                        it.javaClass.simpleName ==
                                            "EpubPageTurnHost"
                                    }?.let {
                                        stable =
                                            field(it, "layoutReady") == true &&
                                            field(requireNotNull(field(it, "prepared")), "anchor") == null
                                    }
                                }
                                stable
                            }
                            var identities = emptyList<Int>()
                            activity.onActivity { host ->
                                val views = descendants(host.window.decorView).toList()
                                identities = views.filterIsInstance<WebView>().map(System::identityHashCode)
                                row.put("webViews", identities.size)
                                val turn = views.first { it.javaClass.simpleName == "EpubPageTurnHost" }
                                row.put("viewportWidth", turn.width).put("viewportHeight", turn.height)
                                val prepared = requireNotNull(field(turn, "prepared"))
                                val pages = listOfNotNull(field(prepared, "current"))
                                val bitmaps = pages.map {
                                    field(it, "bitmap") as Bitmap
                                }.distinctBy(System::identityHashCode)
                                row.put("pageBitmapBytes", bitmaps.sumOf { it.allocationByteCount.toLong() })
                                row.put("pageBitmapCount", bitmaps.size)
                            }
                            activity.onActivity { visible = false }
                            compose.waitForIdle()
                            activity.onActivity { host ->
                                descendants(host.window.decorView).first {
                                    it.javaClass.simpleName == "EpubPageTurnHost"
                                }.visibility =
                                    View.INVISIBLE
                                descendants(host.window.decorView).filterIsInstance<WebView>().forEach { it.onPause() }
                            }
                            row.put("retained", snapshot("$prefix-retained"))
                            activity.onActivity { host ->
                                val turn = descendants(host.window.decorView).first {
                                    it.javaClass.simpleName ==
                                        "EpubPageTurnHost"
                                }
                                turn.javaClass.getMethod(
                                    "setPagePreparationEnabled",
                                    Boolean::class.javaPrimitiveType,
                                ).invoke(turn, false)
                                turn.javaClass.getMethod("invalidatePreparedPages").invoke(turn)
                            }
                            row.put("retainedWithoutBitmaps", snapshot("$prefix-no-bitmaps-retained"))
                            activity.onActivity { host ->
                                visible = true
                                val turn = descendants(host.window.decorView).first {
                                    it.javaClass.simpleName ==
                                        "EpubPageTurnHost"
                                }
                                turn.visibility = View.VISIBLE
                                descendants(host.window.decorView).filterIsInstance<WebView>().forEach { it.onResume() }
                            }
                            compose.waitForIdle()
                            activity.onActivity { host ->
                                assertEquals(
                                    "会话恢复必须复用同一组 WebView",
                                    identities,
                                    descendants(
                                        host.window.decorView,
                                    ).filterIsInstance<WebView>().map(System::identityHashCode).toList(),
                                )
                            }
                            activity.onActivity {
                                active = null
                                visible = false
                            }
                            compose.waitForIdle()
                        } finally {
                            activity.onActivity { active = null }
                            withContext(Dispatchers.IO) { session.close() }
                        }
                        SystemClock.sleep(1500)
                        activity.onActivity { host ->
                            assertFalse(descendants(host.window.decorView).any { it is WebView })
                        }
                        row.put("released", snapshot("$prefix-released"))
                        reports.put(row)
                        File(folder, "report.json").writeText(reports.toString(2))
                    }
                }
            }
        } finally {
            active?.close()
            active = null
            File(folder, "report.json").writeText(reports.toString(2))
            saved.forEach { (id, position) -> assertEquals("原书进度不得变化", position, deps.positions().position(id)) }
        }
    }

    private var currentPath = ""
    private fun snapshot(label: String): JSONArray {
        Runtime.getRuntime().gc()
        System.runFinalization()
        Runtime.getRuntime().gc()
        SystemClock.sleep(800)
        return JSONArray().apply {
            repeat(3) { sample ->
                val processes = shell("dumpsys activity processes")
                File(folder, "$label-$sample-processes.txt").writeText(processes)
                val selected = Regex("(?m)(?=^  \\*(?:APP|PERS)\\* )").split(processes).mapNotNull { block ->
                    val packages = Regex("packageList=\\{([^}]+)\\}").find(block)?.groupValues?.get(1)
                        ?.split(',')?.map(String::trim).orEmpty()
                    if ("io.shenread.app.debug" !in packages) return@mapNotNull null
                    Regex("ProcessRecord\\{\\S+ (\\d+):([^/}]+)").find(block)?.let {
                        it.groupValues[1].toInt() to it.groupValues[2]
                    }
                }.distinctBy { it.first }
                check(selected.any { it.first == Process.myPid() }) { "未找到应用进程" }
                if (label.endsWith("retained")) {
                    check(
                        selected.any {
                            "sandboxed_process" in it.second
                        },
                    ) { "未找到当前应用的 WebView 渲染进程" }
                }
                val values = JSONArray()
                selected.forEach { (pid, name) ->
                    val memory = shell("dumpsys meminfo $pid")
                    File(folder, "$label-$sample-$pid-meminfo.txt").writeText(memory)
                    val pss = Regex("TOTAL PSS:\\s*(\\d+)").find(memory)?.groupValues?.get(1)?.toLong()
                        ?: error("无法读取进程 PSS: $name")
                    values.put(
                        JSONObject().put("pid", pid).put("role", if (pid == Process.myPid()) "app" else "webview")
                            .put("pssKiB", pss),
                    )
                }
                put(
                    JSONObject().put("processes", values).put(
                        "managedHeapBytes",
                        Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory(),
                    )
                        .put("nativeHeapBytes", Debug.getNativeHeapAllocatedSize()),
                )
                SystemClock.sleep(350)
            }
        }
    }
    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        FileInputStream(it.fileDescriptor).bufferedReader().use { source -> source.readText() }
    }
    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).apply {
        isAccessible =
            true
    }.get(owner)
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
