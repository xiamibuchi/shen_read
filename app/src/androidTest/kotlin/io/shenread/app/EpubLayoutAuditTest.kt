@file:Suppress("MagicNumber", "LongMethod", "TooManyFunctions")

package io.shenread.app

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.inspector.WindowInspector
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.epub.EpubSession
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Opt-in measurements in the real application. Fidelity findings are distinct from harness failures. */
@HiltAndroidTest
class EpubLayoutAuditTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val cases = JSONArray()
    private val checks = JSONArray()
    private val errors = JSONArray()
    private val skipped = JSONArray()
    private lateinit var output: File
    private var screen: MainActivity? = null
    private var label = ""
    private var resource = ""
    private var stage = ""

    @Test fun auditPublicNovelAndIndependentTypographyInPagedAndContinuousReaders() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val experience = arguments.getString("readingExperience") == "true"
        org.junit.Assume.assumeTrue(arguments.getString("epubLayoutAudit") == "true")
        hilt.inject()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java)
        val groups = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java).groups()
        val original = deps.settings().settings.first()
        val selected = groups.selectedGroup.first()
        val run = requireNotNull(arguments.getString("auditRun"))
        output = File(context.getExternalFilesDir(null), "epub-layout-audit/$run").apply { mkdirs() }
        val publicBook = File(requireNotNull(arguments.getString("samplePath")))
        check(publicBook.isFile) { "The downloaded public EPUB is required" }
        val sources = linkedMapOf("kusamakura" to publicBook)
        arguments.getString("publisherSamplePath")?.let { sources["dpfj"] = File(it) }
        listOf("normal", "horizontal", "japanese", "classical", "fullpage", "mixed").forEach { kind ->
            sources[kind] = epubLayoutAuditFixture(File(output, "$kind.epub"), kind, publicBook)
        }
        arguments.getString("auditKinds")?.split(',')?.toSet()?.let { selectedKinds ->
            sources.keys.retainAll(selectedKinds)
        }
        try {
            groups.selectGroup(0)
            for ((kind, source) in sources) {
                for (mode in listOf(ReaderPageTurnEffect.SLIDE, ReaderPageTurnEffect.SCROLL)) {
                    label = "$kind-${mode.name.lowercase()}"
                    resource = if (kind in listOf("kusamakura", "dpfj")) "" else "chapter.xhtml"
                    stage = "import-and-open"
                    var id: BookId? = null
                    try {
                        deps.settings().update(ReaderSettings(useDefaultTextSize = false, pageTurnEffect = mode))
                        id = deps.publications().commit(
                            deps.publications().prepare(Uri.fromFile(source).toString()),
                            null,
                        ).bookId
                        ActivityScenario.launch(MainActivity::class.java).use { activity ->
                            activity.onActivity { screen = it }
                            val tag = "shelf-book:${id.value}"
                            compose.waitUntil(25_000) {
                                compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
                            }
                            compose.onAllNodesWithTag(tag).onFirst().performClick()
                            waitReader(mode)
                            stage = "measure-initial-layout"
                            if (kind == "dpfj") {
                                auditPublisherPages(mode, experience)
                                return@use
                            }
                            if (kind == "kusamakura") {
                                val target = main {
                                    session()!!.metadata.readingOrder.first { Uri.decode(it.href).endsWith("/一.xhtml") }
                                }
                                resource = target.href.substringBefore('#')
                                main { check(session()!!.go(target)) }
                                compose.waitUntil(25_000) {
                                    evaluate("decodeURI(location.pathname).endsWith('/一.xhtml')") ==
                                        "true"
                                }
                                waitReader(mode)
                            }
                            SystemClock.sleep(800)
                            waitInteractive()
                            val initial = measure()
                            cases.put(JSONObject().put("case", label).put("initial", initial))
                            fidelity(kind, initial)
                            if (experience) capture("experience-$label-initial")
                            if (kind == "mixed") verifyMixedResources(mode)
                            if (kind == "normal") {
                                val changed = ReaderSettings(
                                    useDefaultTextSize = false,
                                    pageTurnEffect = mode,
                                    textSizeSp = 22f,
                                    lineSpacingMultiplier = 1.8f,
                                    paragraphIndent = "",
                                    fontId = "serif",
                                    nightMode = true,
                                )
                                deps.settings().update(changed)
                                waitTextSize(22)
                                waitInteractive()
                                val altered = measure().getJSONObject("elements").getJSONObject("normal")
                                checkResult(
                                    "normal-user-typography",
                                    altered.getDouble("size") == 22.0 &&
                                        altered.getString(
                                            "indent",
                                        ) == "0px" && altered.getString("font").contains("serif") &&
                                        kotlin.math.abs(
                                            altered.getString("lineHeight").removeSuffix("px").toDouble() - 39.6,
                                        ) <
                                        .1,
                                    altered,
                                )
                                checkResult(
                                    "normal-night-text",
                                    altered.getString("color") == "rgb(176, 176, 176)",
                                    altered,
                                )
                                deps.settings().update(
                                    ReaderSettings(useDefaultTextSize = false, pageTurnEffect = mode),
                                )
                                waitTextSize(18)
                                waitInteractive()
                                fidelity(kind, measure())
                            }
                            if (mode == ReaderPageTurnEffect.SLIDE &&
                                kind in listOf("normal", "horizontal", "japanese")
                            ) {
                                capture(kind)
                            }
                            if (mode == ReaderPageTurnEffect.SCROLL && kind == "japanese") capture("japanese-scroll")
                            val ready =
                                !initial.optBoolean("loadingOverlay") && (
                                    mode == ReaderPageTurnEffect.SCROLL ||
                                        initial.getJSONObject("native").optBoolean("layoutReady")
                                    )
                            checkResult("reader-ready", ready, initial.getJSONObject("native"))
                            if (!ready) {
                                skipNavigation("Reader remains Loading after complete DOM and 5 seconds")
                                return@use
                            }
                            val before = evaluate(FINGERPRINT)
                            stage = "forward"
                            val accepted = main { session()!!.forward() }
                            checkResult("forward-request-accepted", accepted, initial.getJSONObject("native"))
                            if (!accepted) {
                                skipNavigation("Reader rejected forward request")
                                return@use
                            }
                            resource = ""
                            SystemClock.sleep(1000)
                            waitReader(mode)
                            waitInteractive()
                            checkResult("forward-keeps-reader-ready", !loading(), measure())
                            if (loading()) {
                                skipNavigation("Forward navigation leaves the application showing Loading")
                                return@use
                            }
                            val after = evaluate(FINGERPRINT)
                            checkResult(
                                "forward-changes-visible-text",
                                before != after,
                                JSONObject().put("before", before).put("after", after),
                            )
                            stage = "swipe"
                            if (!swipe(mode, initial.optString("writingMode").startsWith("vertical"))) {
                                skipNavigation("No visible WebView after forward navigation")
                                return@use
                            }
                            SystemClock.sleep(1000)
                            waitReader(mode)
                            val swiped = evaluate(FINGERPRINT)
                            checkResult(
                                "swipe-changes-visible-text",
                                swiped != after,
                                JSONObject().put("before", after).put("after", swiped),
                            )
                            val saved = deps.positions().position(id)
                            if (kind == "normal") {
                                val textAnchor = withContext(Dispatchers.Main) { session()!!.editingLocation() }
                                checkResult(
                                    "normal-mid-book-anchor-available",
                                    textAnchor?.cssSelector != null,
                                    textAnchor.toString(),
                                )
                                if (textAnchor?.cssSelector != null) {
                                    val selector = JSONObject.quote(textAnchor.cssSelector)
                                    val visible = "(function(){var e=document.querySelector($selector);return !!e&&" +
                                        "Array.from(e.getClientRects()).some(function(r){" +
                                        "return r.right>0&&r.left<innerWidth&&" +
                                        "r.bottom>0&&r.top<innerHeight;});})();"
                                    deps.settings().update(
                                        ReaderSettings(
                                            useDefaultTextSize = false,
                                            pageTurnEffect = mode,
                                            textSizeSp = 26f,
                                        ),
                                    )
                                    waitTextSize(26)
                                    waitInteractive()
                                    runCatching { compose.waitUntil(10_000) { evaluate(visible) == "true" } }
                                    checkResult(
                                        "normal-mid-book-reflow-keeps-paragraph",
                                        evaluate(visible) == "true",
                                        measure(),
                                    )
                                    deps.settings().update(
                                        ReaderSettings(useDefaultTextSize = false, pageTurnEffect = mode),
                                    )
                                    waitTextSize(18)
                                    waitInteractive()
                                }
                            }
                            stage = "recreate"
                            activity.recreate()
                            activity.onActivity { screen = it }
                            waitReader(mode)
                            SystemClock.sleep(500)
                            waitInteractive()
                            val restored = deps.positions().position(id)
                            val delta = kotlin.math.abs(
                                (saved?.epub?.progression ?: -1.0) - (restored?.epub?.progression ?: -2.0),
                            )
                            checkResult(
                                "recreate-restores-position",
                                !loading() && saved?.epub?.href == restored?.epub?.href && delta < .035,
                                JSONObject().put(
                                    "saved",
                                    saved.toString(),
                                ).put("restored", restored.toString()).put("progressionDelta", delta),
                            )
                            cases.put(JSONObject().put("case", label).put("afterRecreate", measure()))
                            if (experience) verifyReadingExperience(activity, mode, kind, tag)
                        }
                    } catch (error: Throwable) {
                        val diagnostic = runCatching { measure() }.getOrNull()
                        errors.put(
                            JSONObject().put("case", label).put("stage", stage)
                                .put("diagnostic", diagnostic).put("error", error.stackTraceToString()),
                        )
                    } finally {
                        screen = null
                        id?.let { deps.books().remove(it) }
                        saveReport()
                    }
                }
            }
        } finally {
            deps.settings().update(original)
            groups.selectGroup(selected)
            saveReport()
        }
        assertTrue("Audit harness failures: $errors", errors.length() == 0)
    }

    private fun verifyReadingExperience(
        activity: ActivityScenario<MainActivity>,
        mode: ReaderPageTurnEffect,
        kind: String,
        tag: String,
    ) {
        if (kind == "mixed") {
            stage = "experience-backward-across-writing-axis"
            resource = "OPS/tail.xhtml"
            main { check(session()!!.go(io.shenread.core.model.book.EpubLocation(resource, progression = 0.0))) }
            waitReader(mode)
            waitInteractive()
            SystemClock.sleep(500)
            tapPage(forward = false)
            resource = "OPS/vertical.xhtml"
            waitReader(mode)
            waitInteractive()
            checkResult(
                "experience-backward-crosses-spine-and-restores-vertical-axis",
                evaluate("getComputedStyle(document.body).writingMode==='vertical-rl'") == "true" && !loading(),
                measure(),
            )
            main { check(session()!!.go(io.shenread.core.model.book.EpubLocation(resource, cssSelector = "#p40"))) }
            waitReader(mode)
            waitInteractive()
        }
        stage = "experience-backward-and-forward"
        val initial = visibleAnchor()
        val before = evaluate(FINGERPRINT)
        tapPage(forward = true)
        waitChanged(before, mode)
        checkResult("experience-tap-forward-changes-text", before != evaluate(FINGERPRINT), measure())
        val advanced = evaluate(FINGERPRINT)
        tapPage(forward = false)
        waitChanged(advanced, mode)
        checkResult("experience-tap-backward-changes-text", advanced != evaluate(FINGERPRINT), measure())
        checkResult("experience-forward-back-keeps-original-text", anchorVisible(initial), initial)
        repeat(3) {
            val prior = evaluate(FINGERPRINT)
            tapPage(forward = true)
            waitChanged(prior, mode)
            checkResult("experience-consecutive-forward-${it + 1}", prior != evaluate(FINGERPRINT), measure())
        }
        val anchor = visibleAnchor()
        checkResult("experience-visible-text-anchor-available", anchor != null, anchor)
        checkResult("experience-page-has-no-horizontal-overflow", pageFitsAxis(), measure())
        capture("experience-$label-before-exit")
        val previousSession = main { session() }
        stage = "experience-bookshelf-reopen"
        main { screen!!.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(20_000) {
            main { session() == null } && compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithTag(tag).onFirst().performClick()
        waitReader(mode)
        waitInteractive()
        waitForAnchor(anchor)
        checkResult(
            "experience-bookshelf-reopen-creates-new-session",
            main {
                session() !== previousSession
            },
            measure(),
        )
        checkResult("experience-bookshelf-reopen-restores-visible-text", anchorVisible(anchor), anchor)
        capture("experience-$label-reopened")
        stage = "experience-fresh-activity-reopen"
        main { screen!!.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(20_000) { main { session() == null } }
        activity.close()
        ActivityScenario.launch(MainActivity::class.java).use { fresh ->
            fresh.onActivity { screen = it }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithTag(tag).onFirst().performClick()
            waitReader(mode)
            waitInteractive()
            waitForAnchor(anchor)
            checkResult("experience-fresh-activity-restores-visible-text", anchorVisible(anchor), measure())
        }
    }

    private fun waitChanged(before: String?, mode: ReaderPageTurnEffect) {
        SystemClock.sleep(350)
        compose.waitUntil(10_000) { evaluate(FINGERPRINT)?.let { it != before } == true }
        waitReader(mode)
        waitInteractive()
        SystemClock.sleep(300)
    }

    private fun tapPage(forward: Boolean) {
        val vertical = evaluate("getComputedStyle(document.body).writingMode.startsWith('vertical')") == "true"
        val bounds = main { Rect().also { check(web()!!.getGlobalVisibleRect(it)) } }
        val right = forward != vertical
        val x = bounds.left + bounds.width() * (if (right) .92f else .08f)
        val y = bounds.top + bounds.height() * .55f
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, y, 0).also {
                it.source = InputDevice.SOURCE_TOUCHSCREEN
                instrumentation.sendPointerSync(it)
                it.recycle()
            }
            SystemClock.sleep(40)
        }
    }

    private fun visibleAnchor(): JSONObject? = evaluate(EpubExperienceScripts.ANCHOR)?.let { raw ->
        runCatching { JSONObject(org.json.JSONTokener(raw).nextValue() as String) }.getOrNull()
    }

    private fun anchorVisible(anchor: JSONObject?): Boolean = anchor != null &&
        evaluate(EpubExperienceScripts.visible(anchor)) == "true"

    private fun waitForAnchor(anchor: JSONObject?) {
        if (anchor == null) return
        runCatching { compose.waitUntil(10_000) { anchorVisible(anchor) } }
    }

    private fun pageFitsAxis(): Boolean = evaluate(
        "(function(){var v=getComputedStyle(document.body).writingMode.startsWith('vertical');" +
            "return v?document.scrollingElement.scrollHeight<=innerHeight+2:" +
            "getComputedStyle(document.documentElement).getPropertyValue('--USER__view').trim()!==" +
            "'readium-scroll-on'||document.scrollingElement.scrollWidth<=innerWidth+2;})();",
    ) == "true"

    private fun auditPublisherPages(mode: ReaderPageTurnEffect, capturePages: Boolean) {
        for (page in listOf("v001-01-01", "v002-02", "v006-01", "v009-01", "v010-01", "v013-01", "v043-01")) {
            val target = main {
                session()!!.metadata.readingOrder.firstOrNull { it.href.endsWith("p-$page.xhtml") }
                    ?: session()!!.metadata.readingOrder.first {
                        it.href.contains("p-" + page.substringBeforeLast('-'))
                    }
            }
            resource = target.href.substringBefore('#')
            main { check(session()!!.go(target)) }
            waitReader(mode)
            SystemClock.sleep(500)
            waitInteractive()
            val data = measure()
            if (capturePages && page in listOf("v002-02", "v043-01")) capture("experience-$label-$page")
            cases.put(JSONObject().put("case", "$label-$page").put("initial", data))
            checkResult("publisher-$page-vertical", data.getString("writingMode").startsWith("vertical"), data)
            checkResult(
                "publisher-$page-ready",
                !data.optBoolean("loadingOverlay") && (
                    mode == ReaderPageTurnEffect.SCROLL ||
                        data.getJSONObject("native").optBoolean("layoutReady")
                    ),
                data,
            )
            val author =
                JSONObject(
                    org.json.JSONTokener(
                        requireNotNull(
                            evaluate(
                                """
                (function(){var q=function(s,p){var e=document.querySelector(s);return e?getComputedStyle(e)[p]:null;};
                return JSON.stringify({red:q('.color-red','color'),half:q('.font-0em50','fontSize'),
                full:q('body','fontSize'),emphasis:q('.em-sesame','textEmphasisStyle'),tcy:q('.tcy','textCombineUpright')});})();
                                """.trimIndent(),
                            ),
                        ),
                    ).nextValue() as String,
                )
            cases.put(JSONObject().put("case", "$label-$page").put("publisherStyles", author))
            when (page) {
                "v002-02" -> checkResult(
                    "publisher-colors-retained",
                    author.optString("red") == "rgb(255, 0, 0)",
                    author,
                )

                "v013-01" -> checkResult(
                    "publisher-size-hierarchy",
                    author.optString("half").removeSuffix("px").toDoubleOrNull()?.let {
                        it < author.getString("full").removeSuffix("px").toDouble() * .7
                    } == true,
                    author,
                )

                "v006-01" -> checkResult("publisher-tcy", author.optString("tcy") == "all", author)

                "v010-01" -> checkResult("publisher-emphasis", author.optString("emphasis").contains("sesame"), author)
            }
        }
    }

    private fun verifyMixedResources(mode: ReaderPageTurnEffect) {
        resource = "OPS/vertical.xhtml"
        main { check(session()!!.go(io.shenread.core.model.book.EpubLocation(resource, cssSelector = "#p40"))) }
        waitReader(mode)
        waitInteractive()
        try {
            compose.waitUntil(15_000) {
                evaluate(
                    """
            (function(){var e=document.getElementById('p40');if(!e)return false;var range=document.createRange();
            range.setStart(e.firstChild,0);range.setEnd(e.firstChild,1);var r=range.getBoundingClientRect();
            return r.right>0&&r.left<innerWidth&&r.bottom>0&&r.top<innerHeight;})();
                    """.trimIndent(),
                ) == "true"
            }
        } catch (error: Throwable) {
            File(output, "mixed-anchor-$label.json").writeText(
                measure().put("document", evaluate("document.documentElement.outerHTML.slice(0,2400)")).toString(2),
            )
            throw error
        }
        val vertical = measure()
        checkResult(
            "mixed-vertical-anchor-visible",
            !loading() && vertical.getString("writingMode").startsWith("vertical"),
            vertical,
        )
        main { check(session()!!.go(io.shenread.core.model.book.EpubLocation(resource, progression = 1.0))) }
        waitReader(mode)
        waitInteractive()
        try {
            compose.waitUntil(15_000) {
                evaluate(
                    "(function(){var r=document.scrollingElement;" +
                        "return Math.abs(r.scrollLeft)>=r.scrollWidth-innerWidth-1;})();",
                ) == "true"
            }
            checkResult("mixed-vertical-chapter-end-reached", true, measure())
        } catch (error: Throwable) {
            File(output, "mixed-end-$label.json").writeText(measure().toString(2))
            throw error
        }
        main { check(session()!!.forward()) }
        resource = "OPS/tail.xhtml"
        waitReader(mode)
        waitInteractive()
        val horizontal = measure()
        checkResult(
            "mixed-crosses-spine-and-restores-horizontal-axis",
            !loading() && horizontal.getString("writingMode") == "horizontal-tb",
            horizontal,
        )
        resource = "OPS/vertical.xhtml"
        main { check(session()!!.go(io.shenread.core.model.book.EpubLocation(resource, progression = 1.0))) }
        waitReader(mode)
        waitInteractive()
        compose.waitUntil(15_000) {
            evaluate(
                "(function(){var r=document.scrollingElement;" +
                    "return Math.abs(r.scrollLeft)>=r.scrollWidth-innerWidth-1;})();",
            ) == "true"
        }
        check(swipe(mode, vertical = true))
        resource = "OPS/tail.xhtml"
        waitReader(mode)
        waitInteractive()
        checkResult("mixed-chapter-edge-swipe-restores-horizontal-axis", !loading(), measure())
    }

    private fun saveReport() {
        val pass = (0 until checks.length()).count { checks.getJSONObject(it).getBoolean("passed") }
        File(output, "measurements.json").writeText(
            JSONObject().put("cases", cases).put("checks", checks).put("harnessErrors", errors)
                .put("passed", pass).put("failed", checks.length() - pass).put("skipped", skipped.length())
                .put("skippedChecks", skipped).toString(2),
        )
    }

    private fun loading(): Boolean {
        val spinner = SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
            androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate,
        )
        return compose.onAllNodesWithTag("reader-loading").fetchSemanticsNodes().isNotEmpty() ||
            compose.onAllNodes(spinner).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitTextSize(size: Int) {
        compose.waitUntil(15_000) {
            evaluate("parseFloat(getComputedStyle(document.querySelector('#normal')).fontSize)===$size") == "true"
        }
    }

    private fun waitInteractive() {
        val deadline = SystemClock.uptimeMillis() + 7000
        while (SystemClock.uptimeMillis() < deadline && loading()) SystemClock.sleep(100)
        val turnDeadline = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < turnDeadline && main {
                val h = host()
                h?.javaClass?.simpleName == "EpubHostFragment" && h.view?.let {
                    field(it, "preparingSource") == true || field(it, "source") != null
                } == true
            }
        ) {
            SystemClock.sleep(100)
        }
    }

    private fun skipNavigation(reason: String) {
        listOf("forward-changes-visible-text", "swipe-changes-visible-text", "recreate-restores-position").forEach {
            val measured = (0 until checks.length()).any { index ->
                checks.getJSONObject(index).optString("case") == label &&
                    checks.getJSONObject(index).optString("check") == it
            }
            if (!measured) skipped.put(JSONObject().put("case", label).put("check", it).put("reason", reason))
        }
    }

    private fun fidelity(kind: String, data: JSONObject) {
        val elements = data.getJSONObject("elements")
        fun node(id: String) = elements.optJSONObject(id)
        checkResult("images-decoded", data.getInt("brokenImages") == 0, data.getJSONArray("images"))
        if (kind == "normal") {
            val normal = requireNotNull(node("normal"))
            checkResult("normal-body-size", normal.getDouble("size") == 18.0, normal)
            checkResult(
                "normal-line-height",
                kotlin.math.abs(normal.getString("lineHeight").removeSuffix("px").toDouble() - 28.8) < .1,
                normal,
            )
            checkResult("normal-indent", normal.getString("indent") == "36px", normal)
            checkResult("normal-alignment", normal.getString("align") == "justify", normal)
            checkResult("normal-horizontal-writing", data.getString("writingMode") == "horizontal-tb", data)
        }
        if (kind in listOf("japanese", "classical", "kusamakura")) {
            checkResult(
                "vertical-writing",
                data.getString("writingMode").startsWith("vertical"),
                data.getString("writingMode"),
            )
            checkResult(
                "ruby-present-and-smaller",
                data.optJSONObject("ruby")?.let {
                    it.getDouble("noteSize") < it.getDouble("baseSize") && it.getDouble("noteSize") >= 8 &&
                        it.getDouble("noteHeight") > 0
                } == true,
                data.optJSONObject("ruby"),
            )
        }
        if (kind == "horizontal" || kind == "japanese") {
            val base = node("normal")!!.getDouble("size")
            checkResult(
                "dialogue-size-hierarchy",
                node("large")!!.getDouble("size") / base > 1.4 &&
                    node("small")!!.getDouble("size") / base < .85,
                elements,
            )
            checkResult("author-text-color", node("colored")!!.getString("color") == "rgb(180, 0, 0)", node("colored"))
            checkResult(
                "embedded-font-selected",
                node("embedded")!!.getString("font").contains("foobar"),
                JSONObject().put("node", node("embedded")).put("faces", data.getJSONArray("fontFaces")),
            )
        }
        if (kind == "horizontal") {
            val image = node("center-image")!!
            val parent = node("centered")!!
            checkResult(
                "illustration-centered",
                kotlin.math.abs(
                    image.getDouble("x") + image.getDouble("width") / 2 -
                        (parent.getDouble("x") + parent.getDouble("width") / 2),
                ) < 3,
                JSONObject().put("image", image).put("parent", parent),
            )
            checkResult(
                "image-float-preserved",
                node("float-image")!!.getString("float") == "left",
                node("float-image"),
            )
            checkResult("text-really-wraps-image", data.optBoolean("wrapsImage"), data)
        }
        if (kind == "japanese") {
            checkResult(
                "emphasis-preserved",
                node("emphasis")!!.getString("emphasis").contains("sesame"),
                node("emphasis"),
            )
            checkResult("tate-chu-yoko-preserved", node("tcy")!!.getString("combine") == "all", node("tcy"))
            // Range boxes include line leading: a negative gap does not prove overlapping glyphs.
        }
        if (kind == "fullpage") {
            val image = node("full-image")!!
            checkResult(
                "whole-illustration-fits-one-viewport",
                image.getDouble("height") <= data.getDouble("innerHeight") + 2 &&
                    image.getDouble("width") <= data.getDouble("innerWidth") + 2,
                JSONObject().put("image", image)
                    .put("viewport", "${data.getInt("innerWidth")}x${data.getInt("innerHeight")}"),
            )
            if (data.optString("userView") == "readium-paged-on") {
                val pageBreak = data.getJSONObject("illustrationPageBreak")
                checkResult(
                    "author-fullpage-break-separates-following-prose",
                    !pageBreak.getBoolean("followingTextVisible"),
                    pageBreak,
                )
            }
        }
    }

    private fun checkResult(name: String, passed: Boolean, detail: Any?) {
        checks.put(JSONObject().put("case", label).put("check", name).put("passed", passed).put("detail", detail))
    }

    private fun fragments(manager: FragmentManager): Sequence<Fragment> = sequence {
        manager.fragments.forEach {
            yield(it)
            yieldAll(fragments(it.childFragmentManager))
        }
    }

    private fun host() = screen?.let { fragments(it.supportFragmentManager) }?.firstOrNull {
        it.javaClass.simpleName in listOf("EpubFlowFragment", "EpubHostFragment")
    }

    private fun field(owner: Any, key: String): Any? = owner.javaClass.getDeclaredField(key).apply {
        isAccessible = true
    }.get(owner)
    private fun session() = host()?.let { field(it, "session") as? EpubSession }
    private fun webs() = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::readerWorkflowWebViews)
    private fun web() = webs().filter {
        it.isShown && it.tag != "shenread-epub-note" && it.url.orEmpty().contains("readium") &&
            Uri.decode(it.url.orEmpty()).contains(Uri.decode(resource))
    }.filter { it.getGlobalVisibleRect(Rect()) }
        .maxByOrNull { view -> Rect().also { view.getGlobalVisibleRect(it) }.let { it.width() * it.height() } }

    private fun <T> main(block: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(block()) }
        return result.get()
    }

    private fun evaluate(script: String): String? {
        val result = AtomicReference<String?>()
        val latch = CountDownLatch(1)
        main {
            val view = web()
            if (view ==
                null
            ) {
                latch.countDown()
            } else {
                view.evaluateJavascript(script) {
                    result.set(it)
                    latch.countDown()
                }
            }
        }
        if (!latch.await(3, TimeUnit.SECONDS)) return null
        return result.get()
    }

    private fun waitReader(mode: ReaderPageTurnEffect) {
        try {
            compose.waitUntil(30_000) {
                main {
                    session() != null &&
                        (
                            mode != ReaderPageTurnEffect.SCROLL ||
                                host()?.javaClass?.simpleName in listOf("EpubFlowFragment", "EpubHostFragment")
                            )
                } &&
                    evaluate(
                        "document.readyState==='complete'&&document.documentElement.hasAttribute('data-shenread-rich')",
                    ) ==
                    "true"
            }
        } catch (error: Throwable) {
            val diagnostic = main {
                val h = host()
                JSONObject().put("resource", resource).put("host", h?.javaClass?.simpleName)
                    .put(
                        "layout",
                        h?.view?.let { view ->
                            view.javaClass.methods.firstOrNull {
                                it.name.startsWith("layoutDiagnostic")
                            }?.invoke(view)
                        },
                    )
                    .put(
                        "webs",
                        JSONArray(
                            webs().map { view ->
                                JSONObject().put("url", view.url)
                                    .put("shown", view.isShown).put(
                                        "rect",
                                        Rect().also {
                                            view.getGlobalVisibleRect(it)
                                        }.toString(),
                                    )
                            }.toList(),
                        ),
                    )
            }
            File(output, "timeout-$label.json").writeText(diagnostic.toString(2))
            throw error
        }
    }

    private fun measure(): JSONObject {
        val raw = requireNotNull(evaluate(MEASURE))
        val decoded = org.json.JSONTokener(raw).nextValue() as String
        val result = JSONObject(decoded).put(
            "native",
            main {
                val h = host()
                JSONObject().put("host", h?.javaClass?.simpleName).put("resource", resource).put(
                    "urls",
                    JSONArray(
                        webs().map {
                            it.url
                        }.toList(),
                    ),
                )
                    .put(
                        "webScroll",
                        web()?.let { view ->
                            JSONObject().put("x", view.scrollX).put("y", view.scrollY).put("width", view.width)
                                .put("left", view.canScrollHorizontally(-1)).put("right", view.canScrollHorizontally(1))
                        },
                    )
                    .put("explicitLocation", session()?.let { field(it, "explicitLocation").toString() })
                    .put("explicitRetries", session()?.let { field(it, "explicitRetries") })
                    .put(
                        "layoutDiagnostic",
                        if (h?.javaClass?.simpleName == "EpubHostFragment") {
                            h.view?.let { view ->
                                view.javaClass.methods.firstOrNull {
                                    it.name.startsWith("layoutDiagnostic")
                                }?.invoke(view)
                            }
                        } else {
                            null
                        },
                    )
                    .put(
                        "layoutReady",
                        if (h?.javaClass?.simpleName ==
                            "EpubHostFragment"
                        ) {
                            h.view?.let { field(it, "layoutReady") }
                        } else {
                            null
                        },
                    )
            },
        )
        return result.put("loadingOverlay", loading())
    }

    private fun swipe(mode: ReaderPageTurnEffect, vertical: Boolean): Boolean {
        val bounds = main { Rect().takeIf { host()?.view?.getGlobalVisibleRect(it) == true } } ?: return false
        val startX = if (mode ==
            ReaderPageTurnEffect.SCROLL && !vertical
        ) {
            bounds.exactCenterX()
        } else {
            bounds.left +
                bounds.width() * (if (vertical) .25f else .75f)
        }
        val endX = if (mode ==
            ReaderPageTurnEffect.SCROLL && !vertical
        ) {
            startX
        } else {
            bounds.left + bounds.width() * (if (vertical) .75f else .25f)
        }
        val startY =
            bounds.top + bounds.height() * (if (mode == ReaderPageTurnEffect.SCROLL && !vertical) .75f else .5f)
        val endY = bounds.top + bounds.height() * (if (mode == ReaderPageTurnEffect.SCROLL && !vertical) .3f else .5f)
        val start = SystemClock.uptimeMillis()
        for (step in 0..12) {
            val action = when (step) {
                0 -> MotionEvent.ACTION_DOWN
                12 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(
                start,
                SystemClock.uptimeMillis(),
                action,
                startX + (endX - startX) * step / 12,
                startY + (endY - startY) * step / 12,
                0,
            )
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.sendPointerSync(event)
            event.recycle()
            SystemClock.sleep(16)
        }
        return true
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        val frames = CountDownLatch(1)
        main {
            screen!!.window.decorView.postOnAnimation {
                screen!!.window.decorView.postOnAnimation { frames.countDown() }
            }
        }
        check(frames.await(3, TimeUnit.SECONDS)) { "Reader did not submit a display frame" }
        val bounds = main { Rect().also { check(web()!!.getGlobalVisibleRect(it)) } }
        val raw = instrumentation.uiAutomation.takeScreenshot()
        val crop = Bitmap.createBitmap(raw, bounds.left, bounds.top, bounds.width(), bounds.height())
        val scaled = Bitmap.createScaledBitmap(crop, 600, (crop.height * 600.0 / crop.width).toInt(), true)
        File(output, "$name.png").outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
        scaled.recycle()
        crop.recycle()
        raw.recycle()
    }

    private companion object {
        val FINGERPRINT = """
            (function(){return JSON.stringify({x:scrollX,y:scrollY,visible:Array.from(document.querySelectorAll('p')).filter(function(e){
            return Array.from(e.getClientRects()).some(function(r){return r.right>2&&r.left<innerWidth-2&&r.bottom>2&&r.top<innerHeight-2;});
            }).map(function(e){return (e.id||'')+':'+e.textContent.slice(0,45);}).slice(0,6)});})();
        """.trimIndent()
        val MEASURE = """
            (function(){var ids=['normal','large','small','colored','embedded','centered','center-image','float-image','wrap-text','full-image','emphasis','tcy'];
            var result={url:location.href,writingMode:getComputedStyle(document.body).writingMode,innerWidth:innerWidth,innerHeight:innerHeight,
            scrollWidth:document.documentElement.scrollWidth,scrollHeight:document.documentElement.scrollHeight,scrollX:scrollX,scrollY:scrollY,
            userView:getComputedStyle(document.documentElement).getPropertyValue('--USER__view').trim(),elements:{}};
            ids.forEach(function(id){var e=document.getElementById(id);if(!e)return;var s=getComputedStyle(e),r=e.getBoundingClientRect();
            result.elements[id]={size:parseFloat(s.fontSize),font:s.fontFamily,color:s.color,align:s.textAlign,indent:s.textIndent,float:s.cssFloat,
            emphasis:s.textEmphasisStyle||s.webkitTextEmphasisStyle,emphasisColor:s.textEmphasisColor,combine:s.textCombineUpright,
            x:r.x,y:r.y,width:r.width,height:r.height,lineHeight:s.lineHeight,writingMode:s.writingMode};});
            result.fontFaces=Array.from(document.fonts).map(function(f){return {family:f.family,status:f.status};});
            result.images=Array.from(document.images).map(function(i){var r=i.getBoundingClientRect();return {src:i.getAttribute('src'),complete:i.complete,
            naturalWidth:i.naturalWidth,width:r.width,height:r.height};});result.brokenImages=result.images.filter(function(i){return !i.complete||!i.naturalWidth;}).length;
            var plate=document.getElementById('plate'),following=plate&&plate.nextElementSibling;
            if(following){var f=following.getBoundingClientRect();result.illustrationPageBreak={
              authoredBreakAfter:getComputedStyle(plate).breakAfter,followingTextVisible:f.right>0&&f.left<innerWidth&&f.bottom>0&&f.top<innerHeight,
              followingLeft:f.left,followingTop:f.top,followingBottom:f.bottom,viewportWidth:innerWidth,viewportHeight:innerHeight};}
            var ruby=document.querySelector('ruby'),rt=ruby&&ruby.querySelector('rt');if(rt){var range=document.createRange();range.selectNode(ruby.firstChild);
            var b=range.getBoundingClientRect(),r=rt.getBoundingClientRect(),v=result.writingMode.indexOf('vertical')===0;
            result.ruby={text:rt.textContent,baseSize:parseFloat(getComputedStyle(ruby).fontSize),noteSize:parseFloat(getComputedStyle(rt).fontSize),
            noteHeight:r.height,noteWidth:r.width,baseWidth:b.width,baseHeight:b.height,gap:v?r.left-b.right:b.top-r.bottom};}
            var image=document.getElementById('float-image'),text=document.getElementById('wrap-text');if(image&&text){
            var i=image.getBoundingClientRect(),range=document.createRange();range.selectNodeContents(text);result.wrapsImage=Array.from(range.getClientRects()).some(function(r){
            return r.left>=i.right-2&&r.top<i.bottom&&r.bottom>i.top;});}
            result.firstEmphasis=Array.from(document.querySelectorAll('span')).filter(function(e){return getComputedStyle(e).textEmphasisStyle!=='none';}).slice(0,4).map(function(e){
            return {text:e.textContent.slice(0,30),style:getComputedStyle(e).textEmphasisStyle};});
            var a=window.__shenreadNavigationAnchor;result.navigationAnchor=a?{active:a.active,ready:a.ready,failed:a.failed,corrections:a.corrections}:null;
            var p=document.getElementById('p40');if(p&&p.firstChild&&p.firstChild.nodeType===3){var range=document.createRange();
            range.setStart(p.firstChild,0);range.setEnd(p.firstChild,1);var r=range.getBoundingClientRect();
            result.p40={left:r.left,right:r.right,top:r.top,bottom:r.bottom};}
            return JSON.stringify(result);})();
        """.trimIndent()
    }
}
