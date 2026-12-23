@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.data.source.*
import io.shenread.core.database.ShenReadDatabase
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceAdvancedManagementTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
    private val sources = RoomBookSourceRepository(db.bookSourceDao(), Dispatchers.IO)
    private val imports = SourceImportManager(db, sources, Dispatchers.IO)
    private val sessions = SourceSessionRepository(context)
    private val url = "https://advanced.test"
    private val original = """
        {"bookSourceUrl":"https://advanced.test","bookSourceName":"本地","bookSourceGroup":"收藏","enabled":false}
    """

    @After fun close() {
        sessions.saveVariables(url, "{}")
        sessions.clearCookies(url)
        db.close()
    }

    @Test fun previewIsReadOnlyAndCommitPreservesChoicesAndRejectsStaleSnapshotAtomically() = runBlocking {
        sources.import(original)
        val incoming = """[
            {"bookSourceUrl":"https://advanced.test","bookSourceName":"远端","bookSourceGroup":"远端分组","enabled":true,"customField":"保留"},
            {"bookSourceUrl":"https://new.test","bookSourceName":"新增"},
            {"bookSourceUrl":"https://advanced.test","bookSourceName":"重复"},
            {"bookSourceUrl":"https://invalid.test"}
        ]"""
        val preview = imports.preview(incoming)
        assertEquals(1, sources.count())
        assertEquals("本地", sources.getSource(url)!!.name)
        assertEquals("更新", preview[0].status)
        assertTrue(preview[0].differences.isNotEmpty())
        assertNotNull(preview[2].error)
        assertNotNull(preview[3].error)
        sources.setGroup(setOf(url), "期间编辑")
        assertTrue(runCatching { imports.commit(preview, setOf(0, 1), SourceImportOptions()) }.isFailure)
        assertNull(sources.getSource("https://new.test"))
        val fresh = imports.preview(incoming)
        imports.commit(fresh, setOf(0), SourceImportOptions(keepName = true))
        assertEquals(1, sources.count())
        assertEquals("本地", sources.getSource(url)!!.name)
        assertFalse(sources.getSource(url)!!.enabled)
        assertTrue(sources.exportAll().contains("期间编辑"))
        assertTrue(sources.exportAll().contains("customField"))
        imports.commit(imports.preview(incoming), setOf(0), SourceImportOptions(false, false, false))
        assertEquals("远端", sources.getSource(url)!!.name)
        assertTrue(sources.getSource(url)!!.enabled)
    }

    @Test fun omittedDefaultEnabledIsStillAnIdenticalImport() = runBlocking {
        val minimal = """{"bookSourceUrl":"https://advanced.test","bookSourceName":"本地"}"""
        sources.import(minimal)
        val item = imports.preview(minimal).single()
        assertEquals("相同", item.status)
        assertTrue(item.differences.isEmpty())
        sources.setEnabled(url, false)
        assertEquals("更新", imports.preview(minimal).single().status)
    }

    @Test fun cleanupArchivesFailedDefinitionsAndSkipsThemUntilExplicitlyRestored() = runBlocking {
        val preview = imports.preview(original)
        imports.save(preview, emptySet(), SourceImportOptions(), setOf(preview.single().index))
        assertTrue(sources.observeAllIncludingDisabled().first().single().removed)
        assertTrue(sources.observeAll().first().isEmpty())
        assertEquals(0, sources.import(original).imported)
        val removed = imports.preview(original).single()
        assertEquals("已移除", removed.status)
        assertEquals(0, imports.commit(listOf(removed), setOf(removed.index), SourceImportOptions()).imported)
        val restored = imports.commit(listOf(removed), setOf(removed.index), SourceImportOptions(restoreRemoved = true))
        assertEquals(1, restored.imported)
        assertFalse(sources.observeAllIncludingDisabled().first().single().removed)
        assertFalse(sources.getSource(url)!!.enabled)
    }

    @Test fun realRulesCheckAllStagesAndDebugReturnsResponseLogsAndScriptErrors() = runBlocking {
        sources.import(fixtureSource)
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                val body = when {
                    spec.url.contains("/search") -> "<div class='item'><a href='/book'>测试书</a></div>"
                    spec.url.endsWith("/book") -> "<h1>测试书</h1><a class='chapter' href='/chapter'>第一章</a>"
                    else -> "<div id='content'>测试正文</div>"
                }
                return HttpResult(spec.url, spec.url, body, 200)
            }
        }
        val diagnostics = SourceDiagnosticsRepository(sources, host, sessions, SourceRateLimiter(), Dispatchers.IO)
        val result = diagnostics.check(url, SourceCheckOptions()) {}
        assertEquals(4, result.results.size)
        assertTrue(result.results.all { it.status == "通过" })
        val debug = diagnostics.debug(url, SourceStage.SEARCH, "测试", "", "", 3)
        assertTrue(debug.output.contains("测试书"))
        assertTrue(debug.logs.any { it.contains("HTTP 200") })
        assertTrue(debug.response.contains("class='item'"))
        val error = diagnostics.debug(url, SourceStage.RULE, url, "@js:throw new Error('规则报错')", "fixture", 3)
        assertTrue(error.output.contains("规则报错"))
        val missing = diagnostics.check(url, SourceCheckOptions(stages = setOf(SourceStage.CONTENT))) {}
        assertEquals("失败", missing.results.single().status)
    }

    @Test fun variablesReachRuntimeAndInfiniteScriptCanTimeout() = runBlocking {
        sources.import(fixtureSource)
        sessions.saveVariables(url, """{"token":"seed-value","source":"source-value"}""")
        assertTrue(runCatching { sessions.saveVariables(url, "{\"token\":[]}") }.isFailure)
        val diagnostics =
            SourceDiagnosticsRepository(sources, HostServices.Empty, sessions, SourceRateLimiter(), Dispatchers.IO)
        val debug = diagnostics.debug(
            url,
            SourceStage.RULE,
            url,
            "@js:java.log('debug-line');java.getVariable('token') + ':' + source.getVariable()",
            "fixture",
            3,
        )
        assertEquals("seed-value:source-value", debug.output)
        assertTrue(debug.logs.contains("debug-line"))
        val started = System.currentTimeMillis()
        val timed = diagnostics.debug(url, SourceStage.RULE, url, "@js:while(true){}", "fixture", 1)
        assertTrue(timed.output.startsWith("失败"))
        assertTrue(System.currentTimeMillis() - started < 5000)
        assertEquals("seed-value", SourceSessionRepository(context).variables(url)["token"])
    }

    @Test fun cookieEditingIsAtomicSourceScopedAndRestorableWithAttributes() {
        val cookie = "https://cookie.test/api/ | token=abc; Path=/api/; Secure; HttpOnly"
        sessions.saveCookies(url, cookie)
        assertEquals("token=abc", CookieStore.cookieHeader(url, "https://cookie.test/api/test"))
        assertEquals("", CookieStore.cookieHeader("another-source", "https://cookie.test/api/test"))
        assertEquals("", CookieStore.cookieHeader(url, "http://cookie.test/api/test"))
        assertEquals("", CookieStore.cookieHeader(url, "https://cookie.test/other"))
        assertTrue(runCatching { sessions.saveCookies(url, "bad cookie") }.isFailure)
        assertTrue(sessions.cookies(url).contains("HttpOnly", true))
        val persisted = sessions.cookies(url)
        CookieStore.onChanged = null
        CookieStore.clearAll()
        val restored = SourceSessionRepository(context)
        assertEquals(persisted, restored.cookies(url))
        restored.saveCookies(url, "")
        assertEquals("", restored.cookies(url))
    }

    @Test fun completedCheckStatusSurvivesRecreationAndARecheckReplacesOnlyItsSource() {
        val first = SourceCheckResult(
            "$url/status",
            "检查源",
            listOf(SourceStageResult(SourceStage.SEARCH, "通过", "找到书", 15)),
            checkedAt = 100,
        )
        val other = first.copy(url = "$url/other")
        sessions.saveCheckResult(first)
        sessions.saveCheckResult(other)
        val restored = SourceSessionRepository(context)
        assertTrue(restored.checkStates.value.getValue(first.url).passed)
        assertEquals(100L, restored.checkStates.value.getValue(first.url).checkedAt)
        restored.saveCheckResult(
            first.copy(results = listOf(SourceStageResult(SourceStage.CONTENT, "失败", "无正文", 30))),
        )
        assertFalse(restored.checkStates.value.getValue(first.url).passed)
        assertTrue(restored.checkStates.value.getValue(other.url).passed)
        assertEquals(30L, restored.checkStates.value.getValue(first.url).elapsedMs)
    }

    private val fixtureSource = """{
        "bookSourceUrl":"https://advanced.test","bookSourceName":"检查源","searchUrl":"/search?q={{key}}",
        "ruleSearch":{"bookList":"class.item","name":"a@text","bookUrl":"a@href"},
        "ruleBookInfo":{"name":"h1@text"},
        "ruleToc":{"chapterList":"class.chapter","chapterName":"text","chapterUrl":"href"},
        "ruleContent":{"content":"id.content@text"}
    }"""
}

