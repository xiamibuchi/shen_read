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
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.BookExportInfo
import io.shenread.core.model.book.BookExportKind
import io.shenread.core.model.book.BookExportOption
import io.shenread.core.ui.component.BookExportSheet
import io.shenread.core.ui.component.CorrectedBookExport
import io.shenread.core.ui.component.rememberBookExport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** Keeps the platform picker boundary while exercising the real importer and export repository. */
@HiltAndroidTest
class BookExportHostWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun cancellingSheetDoesNotWriteAndConfirmedSafSelectionProducesUtf8Text() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookExportWorkflowDependencies::class.java)
        val directory = File(context.cacheDir, "export-host-" + UUID.randomUUID()).apply { mkdirs() }
        val source = File(directory, "读书测试.txt").apply { writeText("第一章 起点\n中文导出内容与特殊符号<&>\n") }
        val preview = deps.positions().prepare(Uri.fromFile(source).toString())
        val id = try {
            deps.positions().commit(preview.token, null).bookId
        } finally {
            deps.positions().discard(preview.token)
        }
        val output = File(directory, "output.txt")
        val correctedName = "读书测试_校订版.txt"
        var correctedLaunched = false
        var launched: Intent? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                launched = contract.createIntent(context, input)
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(output)))
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                            ShenReadTheme {
                                val open = rememberBookExport(
                                    id,
                                    deps.exports(),
                                    correctedExport = CorrectedBookExport(correctedName) { correctedLaunched = true },
                                )
                                TextButton(onClick = open) { androidx.compose.material3.Text("导出／阅读备份") }
                            }
                        }
                    }
                }
                compose.onNodeWithText("导出／阅读备份").performClick()
                awaitText("TXT 正文")
                compose.onNodeWithText("关闭").assertDoesNotExist()
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                compose.waitUntil(10_000) { compose.onAllNodesWithText("TXT 正文").fetchSemanticsNodes().isEmpty() }
                assertFalse(output.exists())
                assertNull(launched)
                compose.onNodeWithText("导出／阅读备份").performClick()
                awaitText("TXT 正文")
                val sheet = compose.onNodeWithTag("edge-sheet-surface")
                val originalBounds = sheet.getUnclippedBoundsInRoot()
                compose.onNodeWithTag("book-export-corrected").performScrollTo().performClick().assertIsSelected()
                compose.onNodeWithText(correctedName).assertIsDisplayed()
                assertEquals(originalBounds, sheet.getUnclippedBoundsInRoot())
                compose.runOnIdle { assertFalse(correctedLaunched) }
                compose.onNodeWithTag("book-export-confirm").performClick()
                compose.runOnIdle { assertTrue(correctedLaunched) }
                compose.onNodeWithText("导出／阅读备份").performClick()
                awaitText("TXT 正文")
                compose.onNodeWithTag("book-export-epub").performScrollTo().performClick().assertIsSelected()
                compose.onNodeWithText(correctedName).assertDoesNotExist()
                assertNull(launched)
                assertFalse(output.exists())
                compose.onNodeWithTag("book-export-txt").performScrollTo().performClick().assertIsSelected()
                compose.onNodeWithTag("book-export-confirm").assertIsDisplayed().performClick()
                awaitText("导出完成")
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, launched?.action)
                assertEquals("text/plain", launched?.type)
                assertTrue(launched?.getStringExtra(Intent.EXTRA_TITLE)?.endsWith(".txt") == true)
                assertTrue(output.readText(Charsets.UTF_8).contains("中文导出内容与特殊符号<&>"))
            }
        } finally {
            deps.books().remove(id)
            directory.deleteRecursively()
        }
    }

    @Test fun cachedContentOptionsOnlyApplyToFormatsThatIncludeBodyText() {
        hilt.inject()
        initializeTestWorkManager(InstrumentationRegistry.getInstrumentation().targetContext)
        val info = BookExportInfo(
            listOf(
                BookExportOption(BookExportKind.TXT, "缓存示例.txt", "text/plain"),
                BookExportOption(BookExportKind.READING_DATA_BACKUP, "阅读记录.lgrb", "application/zip"),
            ),
            cachedChapters = 3,
            totalChapters = 8,
            isLocal = false,
        )
        val exports = mutableListOf<Triple<BookExportKind, Boolean, Boolean>>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    ShenReadTheme {
                        BookExportSheet(
                            info,
                            false,
                            null,
                            onExport = { kind, replacements, partial ->
                                exports.add(Triple(kind, replacements, partial))
                            },
                            onCancel = {},
                            onDismiss = {},
                        )
                    }
                }
            }
            awaitText("已缓存 3 / 8 章")
            compose.onNodeWithText("仅导出已缓存内容").performScrollTo().performClick()
            compose.onNodeWithText("应用替换规则").performScrollTo().performClick()
            val save = compose.onNodeWithTag("book-export-confirm")
            save.assertIsDisplayed()
            captureExportSheet()
            save.performClick()
            val sheet = compose.onNodeWithTag("edge-sheet-surface")
            val footer = compose.onNodeWithTag("book-export-footer")
            val fullBounds = sheet.getUnclippedBoundsInRoot()
            val footerBounds = footer.getUnclippedBoundsInRoot()
            compose.onNodeWithTag("book-export-reading_data_backup").performScrollTo().performClick()
            compose.onNodeWithText("已缓存 3 / 8 章").assertDoesNotExist()
            compose.onNodeWithText("仅导出已缓存内容").assertDoesNotExist()
            compose.onNodeWithText("应用替换规则").assertDoesNotExist()
            assertEquals(fullBounds, sheet.getUnclippedBoundsInRoot())
            assertEquals(footerBounds, footer.getUnclippedBoundsInRoot())
            save.assertIsDisplayed().performClick()
            compose.onNodeWithTag("book-export-txt").performScrollTo().performClick()
            assertEquals(fullBounds, sheet.getUnclippedBoundsInRoot())
            assertEquals(footerBounds, footer.getUnclippedBoundsInRoot())
            compose.runOnIdle {
                assertEquals(
                    listOf(
                        Triple(BookExportKind.TXT, true, true),
                        Triple(BookExportKind.READING_DATA_BACKUP, false, false),
                    ),
                    exports,
                )
            }
        }
    }

    @Test fun changingFromLatinOriginalNameToChineseCorrectedNameKeepsSheetBounds() {
        hilt.inject()
        initializeTestWorkManager(InstrumentationRegistry.getInstrumentation().targetContext)
        val original = "shenread-wolf-review.epub"
        val corrected = "狼与香辛料 1_校订版.epub"
        val options = BookExportInfo(
            listOf(BookExportOption(BookExportKind.ORIGINAL, original, "application/epub+zip")),
            cachedChapters = 0,
            totalChapters = 0,
            isLocal = true,
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    ShenReadTheme {
                        BookExportSheet(
                            options,
                            busy = false,
                            status = null,
                            onExport = { _, _, _ -> },
                            onCancel = {},
                            onDismiss = {},
                            correctedExport = CorrectedBookExport(corrected) {},
                        )
                    }
                }
            }
            compose.onNodeWithText(original).assertIsDisplayed()
            val sheet = compose.onNodeWithTag("edge-sheet-surface")
            val footer = compose.onNodeWithTag("book-export-footer")
            val originalSheet = sheet.getUnclippedBoundsInRoot()
            val originalFooter = footer.getUnclippedBoundsInRoot()
            captureExportSheet("book-export-original-name.png")
            compose.onNodeWithTag("book-export-corrected").performClick().assertIsSelected()
            compose.onNodeWithText(corrected).assertIsDisplayed()
            captureExportSheet("book-export-corrected-name.png")
            assertEquals(originalSheet, sheet.getUnclippedBoundsInRoot())
            assertEquals(originalFooter, footer.getUnclippedBoundsInRoot())
            compose.onNodeWithTag("book-export-original").performClick().assertIsSelected()
            compose.onNodeWithText(original).assertIsDisplayed()
            assertEquals(originalSheet, sheet.getUnclippedBoundsInRoot())
            assertEquals(originalFooter, footer.getUnclippedBoundsInRoot())
        }
    }

    private fun captureExportSheet(name: String = "book-export-sheet.png") {
        if (InstrumentationRegistry.getArguments().getString("bookExportCapture") != "true") return
        val instrument = InstrumentationRegistry.getInstrumentation()
        instrument.waitForIdleSync()
        android.os.SystemClock.sleep(250)
        val bitmap = instrument.uiAutomation.takeScreenshot() ?: return
        try {
            val file = File(instrument.targetContext.filesDir, name)
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(30_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
