@file:Suppress("MagicNumber")

package io.shenread.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.contracts.repository.BookSourcePurpose
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.feature.source.SourceScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import javax.inject.Inject

@HiltAndroidTest
class SourceWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Inject lateinit var database: ShenReadDatabase

    @Test fun largeSourceAppearsInListAndExportsWithoutLosingFields() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val sources = EntryPointAccessors.fromApplication(context, FeatureWorkflowDependencies::class.java).sources()
        val args = InstrumentationRegistry.getArguments()
        val existingUrl = args.getString("existingLargeSourceUrl")
        val url = existingUrl ?: "https://large-source-workflow.test"
        val output = File.createTempFile("large-source-export", ".json", context.cacheDir)
        try {
            if (existingUrl == null) {
                val fixture = JSONObject()
                    .put("bookSourceUrl", url)
                    .put("bookSourceName", "超大书源验收")
                    .put("ruleSearch", JSONObject().put("bookList", "class.book"))
                    .put("ruleToc", JSONObject().put("chapterList", "目".repeat(375_000)))
                    .put("unknownField", "完整保留")
                assertEquals(1, sources.import(fixture.toString()).imported)
            }
            val document = requireNotNull(database.bookSourceDao().getDocument(url))
            val expected = JSONObject(requireNotNull(document.rawJson)).put("enabled", document.enabled)
            document.groupName?.let { expected.put("bookSourceGroup", it) }
            val count = args.getString("expectedSourceCount")?.toInt() ?: sources.count()
            val candidate = sources.observeAllIncludingDisabled().first().single { it.source.url == url }.source
            assertNull(candidate.rawJson)
            val search = sources.resolveSource(candidate, BookSourcePurpose.SEARCH)
            assertNull(search.ruleToc)
            assertEquals(document.rawJson, search.rawJson)
            assertNotNull(sources.getReadingSource(url)?.ruleToc)

            val exportOwner = exportTo(output)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        CompositionLocalProvider(LocalActivityResultRegistryOwner provides exportOwner) {
                            ShenReadTheme { SourceScreen(onBack = {}, onLogin = {}) }
                        }
                    }
                }
                waitText("全部 · $count/$count 个")
                compose.onNode(hasSetTextAction()).performTextReplacement(url)
                waitText("全部 · 1/$count 个")
                click(document.name)
                waitText("编辑／替换书源规则")
                waitText("书源标识：$url")
                click("取消")
                click("操作")
                click("导出此书源")
                waitText("书源已导出")
                val exported = JSONArray(output.readText())
                assertEquals(1, exported.length())
                assertEquals(expected.toString(), exported.getJSONObject(0).toString())
            }
        } finally {
            if (existingUrl == null) sources.delete(url)
            output.delete()
        }
    }

    private fun exportTo(output: File) = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(output)))
            }
        }
    }

    @Test fun batchDisableGroupEditAndDeleteViaRealUi() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val sources = EntryPointAccessors.fromApplication(context, FeatureWorkflowDependencies::class.java).sources()
        val urls = setOf("https://source-workflow.test/a", "https://source-workflow.test/b")
        try {
            sources.import(
                """[
                {"bookSourceUrl":"https://source-workflow.test/a","bookSourceName":"书源验收甲"},
                {"bookSourceUrl":"https://source-workflow.test/b","bookSourceName":"书源验收乙"}
            ]""",
            )
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                compose.onNodeWithContentDescription("更多操作").performClick()
                click("书源")
                waitText("书源管理")
                compose.onNode(hasSetTextAction()).performTextInput("书源验收")
                click("批量管理")
                click("全选")
                click("批量操作")
                click("停用")
                compose.waitUntil { runBlocking { urls.all { sources.getSource(it)?.enabled == false } } }
                activity.recreate()
                waitText("已选 2")
                click("批量操作")
                click("设置分组")
                compose.onAllNodes(hasSetTextAction()).onLast().performTextInput("验收分组")
                click("保存")
                compose.waitUntil { runBlocking { sources.exportSelected(urls).contains("验收分组") } }
                click("完成")
                click("书源验收甲")
                waitText("编辑／替换书源规则")
                compose.onNode(hasSetTextAction() and hasText("bookSourceName · 名称"))
                    .performTextReplacement("书源验收改名")
                click("保存")
                waitText("书源验收改名")
                assertFalse(sources.getSource(urls.first())!!.enabled)
                click("批量管理")
                click("全选")
                click("批量操作")
                click("删除选中")
                waitText("删除 2 个书源")
                click("删除")
                compose.waitUntil { runBlocking { urls.all { sources.getSource(it) == null } } }
            }
        } finally {
            sources.delete(urls)
        }
    }

    private fun click(text: String) {
        waitText(text)
        val node = compose.onNode(hasText(text) and hasClickAction())
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    private fun waitText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
