@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.data.repository.ScopedReaderSettingsRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.*
import io.shenread.core.model.comic.ComicPagePart
import io.shenread.core.model.settings.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ComicReadingTestDatabase {
    fun database(): ShenReadDatabase
}

/** Real importer, image surfaces, reader controls and durable Room positions on one named device. */
@HiltAndroidTest
class ComicReadingWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun layoutOptionsAppearBelowPresetsAndCoverOptionRequiresDoublePages() = workflow { _, settings, _, _ ->
        openMenu("comic-page-0-WHOLE")
        compose.onNodeWithText("外观").performClick()
        compose.onNodeWithText("布局").assertIsSelected()
        compose.onNodeWithText("全局默认").assertIsSelected()
        compose.onNodeWithText("日漫翻页").assertIsSelected()
        compose.onNodeWithText("布局细调").assertDoesNotExist()
        compose.onNodeWithText("阅读方向").assertIsDisplayed()
        val turnMode = compose.onNodeWithText("翻页方式")
        turnMode.assertDoesNotExist()
        compose.onNodeWithText("首页单独显示").assertDoesNotExist()
        capture("reader-appearance-sheet", "reading-settings-layout.png")
        val pageCount = compose.onNodeWithText("每屏页数")
        compose.onNodeWithTag("comic-page-gap-larger").performScrollTo().performClick()
        compose.onNodeWithText("8 dp").assertIsDisplayed()
        compose.waitUntil(10_000) { runBlocking { settings.settings.first().comicPageSpacingDp == 8 } }
        compose.onNodeWithText("双页").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("首页单独显示").performScrollTo().assertIsDisplayed()
        assertEquals(ComicPageMode.DOUBLE, settings.settings.first().comicPageMode)
        capture("reader-appearance-sheet", "reading-settings-double-page.png")
        compose.onNodeWithText("单页").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("首页单独显示").assertDoesNotExist()
        compose.onNodeWithText("翻页").performClick().assertIsSelected()
        turnMode.assertIsDisplayed()
        compose.onNodeWithText("分页停靠").assertIsDisplayed()
        compose.onNodeWithTag("reader-auto-turn-slower").performClick()
        compose.onNodeWithText("40 秒").assertIsDisplayed()
        compose.waitUntil(10_000) { runBlocking { settings.settings.first().autoTurnIntervalSeconds == 40 } }
        capture("reader-appearance-sheet", "reading-settings-page-turn.png")
        compose.onNodeWithText("连续滚动").performClick().assertIsSelected()
        compose.waitUntil(10_000) {
            runBlocking { settings.settings.first().comicLayout == ComicLayoutMode.HORIZONTAL_CONTINUOUS }
        }
        compose.onNodeWithText("布局").performClick()
        pageCount.assertDoesNotExist()
        compose.onNodeWithText("纵向条漫").performScrollTo().performClick().assertIsSelected()
        pageCount.assertDoesNotExist()
        compose.onNodeWithText("首页单独显示").assertDoesNotExist()
        assertEquals(ComicLayoutMode.CONTINUOUS_PAGES, settings.settings.first().comicLayout)
    }

    @Test fun pageExceptionAndTemporaryWholePreviewKeepTheSameOriginalPosition() = workflow {
            deps,
            settings,
            id,
            activity,
        ->
        waitPosition(deps, id, 0)
        turn("下一屏", "comic-page-0-WHOLE")
        waitPosition(deps, id, 1, ComicPagePart.RIGHT)
        openMenu("comic-page-1-RIGHT")
        compose.onNodeWithText("外观").performClick()
        compose.onNodeWithText("本书", substring = false).performClick()
        compose.onNodeWithText("显示").performClick().assertIsSelected()
        compose.onNodeWithText("裁切白边").assertIsDisplayed()
        compose.onNodeWithText("阅读背景").assertExists()
        capture("reader-appearance-sheet", "reading-settings-display.png")
        compose.onNodeWithTag("comic-page-rules").performScrollTo()
        compose.onAllNodesWithTag("comic-wide-image-rule").assertCountEquals(1)
        compose.onNodeWithText("仅这张图（第 2 张）").assertExists()
        compose.onNodeWithText("本书宽图默认").assertDoesNotExist()
        compose.onNodeWithText("宽幅跨页图").assertDoesNotExist()
        compose.onNodeWithText("全局默认").performClick()
        compose.onAllNodesWithTag("comic-wide-image-rule").assertCountEquals(1)
        compose.onNodeWithTag("comic-current-image-rule").assertDoesNotExist()
        compose.onNodeWithText("本书", substring = false).performClick()
        compose.onNodeWithTag("comic-page-rules").performScrollTo()
        capture("comic-page-rules", "page-rules.png")
        compose.onNodeWithTag("comic-preview-whole").performScrollTo().performClick()
        waitTag("comic-close-whole-preview")
        compose.onNodeWithTag("comic-page-1-RIGHT").assertDoesNotExist()
        waitPosition(deps, id, 1, ComicPagePart.RIGHT)
        compose.onNodeWithTag("comic-close-whole-preview").performClick()
        waitTag("comic-page-1-RIGHT")
        waitPosition(deps, id, 1, ComicPagePart.RIGHT)

        openMenu("comic-page-1-RIGHT")
        compose.onNodeWithText("外观").performClick()
        compose.onNodeWithText("本书", substring = false).performClick()
        compose.onNodeWithText("显示").performClick()
        chooseImageRule("comic-current-image-rule", "整张图")
        dismissAppearance()
        waitTag("comic-page-1-WHOLE")
        waitPosition(deps, id, 1, ComicPagePart.RIGHT)
        activity.recreate()
        waitTag("comic-page-1-WHOLE")
        waitPosition(deps, id, 1, ComicPagePart.RIGHT)

        openMenu("comic-page-1-WHOLE")
        compose.onNodeWithText("外观").performClick()
        compose.onNodeWithText("本书", substring = false).performClick()
        compose.onNodeWithText("显示").performClick()
        chooseImageRule("comic-wide-image-rule", "整张显示")
        dismissAppearance()
        assertEquals(
            "Book policy must not change the global default",
            ComicSpreadMode.SPLIT,
            settings.settings.first().comicSpreadMode,
        )

        openMenu("comic-page-1-WHOLE")
        compose.onNodeWithText("外观").performClick()
        compose.onNodeWithText("本书", substring = false).performClick()
        compose.onNodeWithText("显示").performClick()
        chooseImageRule("comic-current-image-rule", "跟随本书")
        dismissAppearance()
        waitTag("comic-page-1-WHOLE")
        openMenu("comic-page-1-WHOLE")
        compose.onNodeWithText("外观").performClick()
        compose.onNodeWithText("本书", substring = false).performClick()
        compose.onNodeWithText("显示").performClick()
        chooseImageRule("comic-wide-image-rule", "拆成两页")
        dismissAppearance()
        waitTag("comic-page-1-RIGHT")
        waitPosition(deps, id, 1, ComicPagePart.RIGHT)
    }

    private fun chooseImageRule(row: String, label: String) {
        compose.onNode(hasAnyAncestor(hasTestTag(row)) and hasText(label)).performScrollTo().performClick()
    }

    @Test fun horizontalMangaKeepsItsHalfAcrossLayouts() = workflow { deps, settings, id, activity ->
        settings.update(
            settings.settings.first().copy(
                comicLayout = ComicLayoutMode.HORIZONTAL_CONTINUOUS,
                comicCropBorders = true,
            ),
        )
        waitTag("fixed-continuous-ready")
        turn("下一屏", "comic-page-0-WHOLE")
        waitPosition(deps, id, 1, ComicPagePart.RIGHT)
        assertPageColor("comic-continuous-viewport", 0x356bce)
        turn("下一屏", "comic-page-1-RIGHT")
        waitPosition(deps, id, 1, ComicPagePart.LEFT)
        assertPageColor("comic-continuous-viewport", 0xd64c4c)
        capture("comic-continuous-viewport", "horizontal-split.png")
        val layouts = listOf(
            ComicLayoutMode.CONTINUOUS_PAGES,
            ComicLayoutMode.VERTICAL_PAGED,
            ComicLayoutMode.HORIZONTAL_PAGED,
        )
        layouts.forEach { layout ->
            settings.update(settings.settings.first().copy(comicLayout = layout))
            waitTag("comic-page-1-LEFT")
            waitPosition(deps, id, 1, ComicPagePart.LEFT)
        }
        settings.update(settings.settings.first().copy(comicLayout = ComicLayoutMode.HORIZONTAL_CONTINUOUS))
        waitTag("fixed-continuous-ready")
        activity.recreate()
        waitTag("comic-page-1-LEFT")
        waitPosition(deps, id, 1, ComicPagePart.LEFT)
        assertPageColor("comic-continuous-viewport", 0xd64c4c)
    }

    @Test fun horizontalLongStripRestoresItsViewport() = workflow { deps, settings, id, activity ->
        settings.update(
            settings.settings.first().copy(
                comicLayout = ComicLayoutMode.HORIZONTAL_CONTINUOUS,
                comicSpreadMode = ComicSpreadMode.KEEP,
            ),
        )
        waitTag("fixed-continuous-ready")
        openMenu("comic-page-0-WHOLE")
        compose.onNodeWithText("目录").performClick()
        compose.onNode(hasText("007-strip.png", substring = true) and hasClickAction()).performClick()
        waitPosition(deps, id, 6)
        waitTag("fixed-continuous-ready")
        val initial = requireNotNull(deps.positions().position(id)?.viewport)
        assertTrue("A long strip must open near its top", initial.y < .1f)
        assertPageColor("comic-continuous-viewport", 0xe6a65b)
        val viewport = compose.onNodeWithTag("comic-continuous-viewport")
        viewport.performTouchInput { swipeUp(startY = height * .8f, endY = height * .2f) }
        compose.waitUntil(30_000) {
            runBlocking { (deps.positions().position(id)?.viewport?.y ?: 0f) > initial.y + .005f }
        }
        waitPosition(deps, id, 6)
        viewport.performTouchInput { doubleClick(center) }
        compose.waitUntil(30_000) { runBlocking { (deps.positions().position(id)?.viewport?.zoom ?: 1f) > 2f } }
        val saved = requireNotNull(deps.positions().position(id)?.viewport)
        capture("comic-continuous-viewport", "horizontal-long.png")
        activity.recreate()
        waitTag("fixed-continuous-ready")
        compose.waitUntil(30_000) { runBlocking { (deps.positions().position(id)?.viewport?.zoom ?: 1f) > 2f } }
        val restored = requireNotNull(deps.positions().position(id)?.viewport)
        assertEquals(saved.x, restored.x, .015f)
        assertEquals(saved.y, restored.y, .015f)
    }

    @Test fun continuousLongPageZoomScrollGapPresetAndRecreationKeepSourceCoordinates() = workflow {
            deps,
            settings,
            id,
            activity,
        ->
        settings.update(
            settings.settings.first().copy(comicLayout = ComicLayoutMode.CONTINUOUS_PAGES, comicPageSpacingDp = 16),
        )
        waitTag("fixed-continuous-ready")
        openMenu("comic-page-0-WHOLE")
        compose.onNodeWithText("目录").performClick()
        compose.onNode(hasText("007-strip.png", substring = true) and hasClickAction()).performClick()
        waitPosition(deps, id, 6)
        waitTag("fixed-continuous-ready")
        val viewport = compose.onNodeWithTag("comic-continuous-viewport")
        viewport.performTouchInput { doubleClick(center) }
        compose.waitUntil(30_000) {
            runBlocking { (deps.positions().position(id)?.viewport?.zoom ?: 1f) > 2f }
        }
        val zoomed = requireNotNull(deps.positions().position(id)?.viewport)
        compose.onAllNodesWithTag("reader-menu").assertCountEquals(0)
        viewport.performTouchInput { swipeUp(startY = height * .8f, endY = height * .2f) }
        compose.waitUntil(30_000) {
            runBlocking { (deps.positions().position(id)?.viewport?.y ?: 0f) > zoomed.y + .005f }
        }
        viewport.performTouchInput { swipeLeft(startX = width * .8f, endX = width * .3f) }
        compose.waitUntil(30_000) {
            runBlocking { (deps.positions().position(id)?.viewport?.x ?: .5f) > .55f }
        }
        val scrolled = requireNotNull(deps.positions().position(id)?.viewport)
        settings.update(settings.settings.first().copy(comicPageSpacingDp = 0))
        waitTag("comic-settings-CONTINUOUS_PAGES-RIGHT_TO_LEFT-0-2")
        assertEquals(scrolled.zoom, deps.positions().position(id)?.viewport?.zoom)
        capture("comic-continuous-viewport", "continuous-zoom.png")
        activity.recreate()
        waitTag("fixed-continuous-ready")
        waitPosition(deps, id, 6)
        compose.waitUntil(30_000) {
            runBlocking { (deps.positions().position(id)?.viewport?.zoom ?: 1f) > 2f }
        }
        val restored = requireNotNull(deps.positions().position(id)?.viewport)
        assertEquals(scrolled.y, restored.y, .01f)
        assertEquals(scrolled.x, restored.x, .01f)
        viewport.performTouchInput { doubleClick(center) }
        compose.waitUntil(30_000) {
            runBlocking { deps.positions().position(id)?.viewport?.zoom == 1f }
        }
        viewport.performTouchInput {
            pinch(
                start0 = center - androidx.compose.ui.geometry.Offset(40f, 0f),
                end0 = center - androidx.compose.ui.geometry.Offset(130f, 0f),
                start1 = center + androidx.compose.ui.geometry.Offset(40f, 0f),
                end1 = center + androidx.compose.ui.geometry.Offset(130f, 0f),
                durationMillis = 500,
            )
        }
        compose.waitUntil(30_000) {
            runBlocking { (deps.positions().position(id)?.viewport?.zoom ?: 1f) > 1.2f }
        }
        assertEquals(3.25f, requireNotNull(deps.positions().position(id)?.viewport).zoom, .2f)
        compose.onNode(
            hasScrollAction(),
        ).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) {
            it(0f, 200_000f)
        }
        compose.waitUntil(30_000) {
            runBlocking { (deps.positions().position(id)?.viewport?.y ?: 0f) > .97f }
        }
    }

    @Test fun splitModesAndRecreationKeepTheSameOriginalHalf() = workflow { deps, settings, id, activity ->
        waitPosition(deps, id, 0)
        turn("下一屏", "comic-page-0-WHOLE")
        waitPosition(deps, id, 1, ComicPagePart.RIGHT)
        turn("下一屏", "comic-page-1-RIGHT")
        waitPosition(deps, id, 1, ComicPagePart.LEFT)
        compose.onNodeWithText("2/7 页 · 左半").assertIsDisplayed()
        assertPageColor("comic-page-1-LEFT", 0xd64c4c)
        capture("comic-page-1-LEFT", "split-left.png")
        val saved = requireNotNull(deps.positions().position(id))

        settings.update(settings.settings.first().copy(comicPageMode = ComicPageMode.DOUBLE))
        waitTag("comic-page-1-WHOLE")
        waitPosition(deps, id, 1, ComicPagePart.LEFT)
        settings.update(settings.settings.first().copy(comicLayout = ComicLayoutMode.WEBTOON))
        waitTag("fixed-continuous-ready")
        waitPosition(deps, id, 1, ComicPagePart.LEFT)
        settings.update(
            settings.settings.first().copy(
                comicLayout = ComicLayoutMode.HORIZONTAL_PAGED,
                comicPageMode = ComicPageMode.SINGLE,
            ),
        )
        waitTag("comic-page-1-LEFT")
        waitPosition(deps, id, 1, ComicPagePart.LEFT)
        assertEquals(saved.pageId, deps.positions().position(id)?.pageId)

        activity.recreate()
        waitTag("comic-page-1-LEFT")
        waitPosition(deps, id, 1, ComicPagePart.LEFT)
        activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitTag("shelf-book:${id.value}")
        waitDurablePosition(id, 1, ComicPagePart.LEFT)
        compose.onAllNodesWithTag("shelf-book:${id.value}").onFirst().performClick()
        waitTag("comic-page-1-LEFT")
        turn("上一屏", "comic-page-1-LEFT")
        waitPosition(deps, id, 1, ComicPagePart.RIGHT)
    }

    @Test fun doublePagesKeepCoverSpreadOrderingAndOddEnding() = workflow { deps, settings, id, _ ->
        settings.update(settings.settings.first().copy(comicPageMode = ComicPageMode.DOUBLE))
        waitTag("comic-page-0-WHOLE")
        turn("下一屏", "comic-page-0-WHOLE")
        waitPosition(deps, id, 1)
        waitTag("comic-page-1-WHOLE")
        turn("下一屏", "comic-page-1-WHOLE")
        waitPosition(deps, id, 2)
        waitTag("comic-page-2-WHOLE")
        waitTag("comic-page-3-WHOLE")
        val earlier = compose.onNodeWithTag("comic-page-2-WHOLE").fetchSemanticsNode().boundsInRoot
        val later = compose.onNodeWithTag("comic-page-3-WHOLE").fetchSemanticsNode().boundsInRoot
        assertTrue("RTL must put the earlier source page on the right", earlier.left >= later.right)
        assertPageColor("comic-page-2-WHOLE", 0x40a86b)
        assertPageColor("comic-page-3-WHOLE", 0xd6a536)
        capture("comic-settings-HORIZONTAL_PAGED-RIGHT_TO_LEFT-0-2", "double-pages.png")
        turn("下一屏", "comic-page-2-WHOLE")
        waitPosition(deps, id, 4)
        turn("下一屏", "comic-page-4-WHOLE")
        waitPosition(deps, id, 6)
        compose.onNodeWithText("7/7 页").assertIsDisplayed()
        compose.onNodeWithTag("comic-page-5-WHOLE").assertIsNotDisplayed()
    }

    @Test fun originalPageDirectoryJumpStartsAtTheFirstMangaHalf() = workflow { deps, _, id, _ ->
        turn("下一屏", "comic-page-0-WHOLE")
        waitPosition(deps, id, 1, ComicPagePart.RIGHT)
        turn("下一屏", "comic-page-1-RIGHT")
        waitPosition(deps, id, 1, ComicPagePart.LEFT)
        openMenu("comic-page-1-LEFT")
        compose.onNodeWithText("目录").performClick()
        compose.onNode(hasText("002-spread.png", substring = true) and hasClickAction()).performClick()
        waitPosition(deps, id, 1, ComicPagePart.RIGHT)
        waitTag("comic-page-1-RIGHT")
    }

    private fun workflow(
        run: suspend (
            BookSearchWorkflowDependencies,
            ScopedReaderSettingsRepository,
            BookId,
            ActivityScenario<MainActivity>,
        ) -> Unit,
    ) = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val appearance = EntryPointAccessors.fromApplication(context, ReaderAppearanceWorkflowDependencies::class.java)
        val settings = appearance.settings() as ScopedReaderSettingsRepository
        val original = settings.settings.first()
        val selectedGroup = deps.groups().selectedGroup.first()
        val source = fixture()
        var id: BookId? = null
        try {
            settings.update(
                ReaderSettings(
                    comicDirection = ComicReadingDirection.RIGHT_TO_LEFT,
                    comicSpreadMode = ComicSpreadMode.SPLIT,
                ),
            )
            deps.groups().selectGroup(0)
            id = deps.publications().commit(deps.publications().prepare(Uri.fromFile(source).toString()), null).bookId
            val book = requireNotNull(id)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                waitTag("shelf-book:${book.value}")
                compose.onAllNodesWithTag("shelf-book:${book.value}").onFirst().performClick()
                waitTag("comic-page-0-WHOLE")
                run(deps, settings, book, activity)
            }
        } finally {
            id?.let {
                settings.followGlobal(it)
                deps.books().remove(it)
            }
            settings.update(original)
            deps.groups().selectGroup(selectedGroup)
            source.delete()
        }
    }

    private fun fixture(): File {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val path = requireNotNull(InstrumentationRegistry.getArguments().getString("comicFixture")) {
            "Run tools/testing/run-comic-checks.ps1 -Stage Device to stage the CBZ fixture"
        }
        require(path.matches(Regex("/data/local/tmp/[A-Za-z0-9/_.-]+")))
        val output = File(instrumentation.targetContext.cacheDir, "Comic-Acceptance-${UUID.randomUUID()}.cbz")
        val descriptor = instrumentation.uiAutomation.executeShellCommand("cat $path")
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            ZipInputStream(input).use { source ->
                ZipOutputStream(output.outputStream()).use { zip ->
                    var entry = source.nextEntry
                    while (entry != null) {
                        zip.putNextEntry(ZipEntry(entry.name))
                        source.copyTo(zip)
                        zip.closeEntry()
                        entry = source.nextEntry
                    }
                    zip.putNextEntry(ZipEntry("acceptance-run.txt"))
                    zip.write(UUID.randomUUID().toString().toByteArray())
                    zip.closeEntry()
                }
            }
        }
        return output
    }

    private fun waitTag(tag: String) = compose.waitUntil(30_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().any { it.boundsInRoot.width > 0 }
    }

    private fun waitPosition(
        deps: BookSearchWorkflowDependencies,
        id: BookId,
        index: Int,
        part: ComicPagePart? = null,
    ) {
        compose.waitUntil(30_000) {
            runBlocking {
                deps.positions().position(id)?.let {
                    it.chapterIndex == index &&
                        (part == null || it.viewport?.comicPart == part)
                } ==
                    true
            }
        }
    }

    private fun waitDurablePosition(id: BookId, index: Int, part: ComicPagePart) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = EntryPointAccessors.fromApplication(context, ComicReadingTestDatabase::class.java).database()
        compose.waitUntil(30_000) {
            runBlocking {
                database.localDocumentDao().position(id.value)?.locatorJson?.let {
                    val saved = JSONObject(it)
                    saved.optInt("chapterIndex") == index &&
                        saved.optJSONObject("viewport")?.optString("comicPart") == part.name
                } == true
            }
        }
    }

    private fun dismissAppearance() {
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).onLast()
            .performSemanticsAction(SemanticsActions.Dismiss) { it() }
        compose.onNodeWithTag("reader-appearance-sheet").assertDoesNotExist()
    }

    private fun openMenu(pageTag: String) {
        if (compose.onAllNodesWithTag("reader-menu").fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag(pageTag).performTouchInput { click(center) }
        }
        waitTag("reader-menu")
    }

    private fun turn(label: String, pageTag: String) {
        openMenu(pageTag)
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasText(label) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(label).performClick()
    }

    private fun assertPageColor(tag: String, rgb: Int) {
        val bitmap = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        assertEquals(rgb or (0xff shl 24), bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
    }

    private fun capture(tag: String, name: String) {
        if (InstrumentationRegistry.getArguments().getString("comicCaptureEvidence") != "true") return
        val runId = InstrumentationRegistry.getArguments().getString("comicRunId") ?: "manual"
        require(runId.matches(Regex("[A-Za-z0-9_-]+")))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val destination = File(context.getExternalFilesDir(null), "comic-acceptance/$runId/$name")
        destination.parentFile?.mkdirs()
        val image = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        val width = minOf(600, image.width)
        val reduced = Bitmap.createScaledBitmap(image, width, image.height * width / image.width, true)
        destination.outputStream().use { reduced.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
