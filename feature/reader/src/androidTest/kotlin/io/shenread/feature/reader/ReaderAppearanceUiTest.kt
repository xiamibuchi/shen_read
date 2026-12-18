package io.shenread.feature.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.settings.*
import io.shenread.core.ui.component.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReaderAppearanceUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pageGapAndAutoTurnTracksWrapAtTheSameWidth() {
        var width by mutableStateOf(390.dp)
        compose.setContent {
            ShenReadTheme {
                Column(Modifier.requiredWidth(width).verticalScroll(rememberScrollState())) {
                    ComicLayoutSettings(ReaderSettings(), {}, showPageTurnMode = false)
                    ReaderPageTurnSettings(ReaderSettings(), {}, effects = emptyList(), showColumns = false)
                }
            }
        }
        val gap = compose.onNodeWithContentDescription("页间距")
        val interval = compose.onNodeWithContentDescription("翻页间隔")
        val gapLabel = compose.onNodeWithText("页间距")
        val intervalLabel = compose.onNodeWithText("自动翻页间隔")
        fun bounds(node: SemanticsNodeInteraction) = node.performScrollTo().getUnclippedBoundsInRoot()

        assertEquals(bounds(gap).left, bounds(interval).left)
        assertTrue(bounds(gap).left > bounds(gapLabel).right)
        assertTrue(bounds(interval).left > bounds(intervalLabel).right)

        compose.runOnIdle { width = 320.dp }
        assertEquals(bounds(gap).left, bounds(interval).left)
        assertEquals(bounds(gap).left, bounds(gapLabel).left)
        assertEquals(bounds(interval).left, bounds(intervalLabel).left)
    }

    @Test fun scopeCardsShowTheMatchingActionBesideTheHint() {
        var forBook by mutableStateOf(false)
        var globalReady by mutableStateOf(false)
        var overridden by mutableStateOf(false)
        var restored = false
        compose.setContent {
            ShenReadTheme {
                Column {
                    ReadingScope(
                        forBook,
                        globalReady,
                        overridden,
                        change = { forBook = it },
                        followGlobal = { overridden = false },
                        restoreDefaults = { restored = true },
                    )
                }
            }
        }
        val global = compose.onNodeWithText("全局默认")
        val book = compose.onNodeWithText("本书")
        val globalHelp = compose.onNodeWithText("影响跟随全局的图书")
        val bookHelp = compose.onNodeWithText("跟随全局，可单独调整")
        val overrideHelp = compose.onNodeWithText("已单独设置")
        val restore = compose.onNodeWithText("恢复默认")
        val sync = compose.onNodeWithText("同步到全局")
        fun assertBesideHint(hint: SemanticsNodeInteraction, action: SemanticsNodeInteraction) {
            val hintBounds = hint.fetchSemanticsNode().boundsInRoot
            val actionBounds = action.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(hintBounds.right <= actionBounds.left)
            assertTrue(hintBounds.center.y in actionBounds.top..actionBounds.bottom)
        }

        global.assertIsSelected().assertIsNotEnabled()
        globalHelp.assertIsDisplayed()
        restore.assertDoesNotExist()
        book.performClick().assertIsSelected()
        global.assertIsNotSelected()
        bookHelp.assertIsDisplayed()
        globalHelp.assertDoesNotExist()
        sync.assertDoesNotExist()
        compose.runOnIdle {
            globalReady = true
            overridden = true
        }
        overrideHelp.assertIsDisplayed()
        restore.assertDoesNotExist()
        assertBesideHint(overrideHelp, sync)
        sync.performClick().assertDoesNotExist()
        compose.runOnIdle { assertFalse(restored) }
        bookHelp.assertIsDisplayed()
        overrideHelp.assertDoesNotExist()
        book.assertIsSelected()
        global.performClick().assertIsSelected()
        book.assertIsNotSelected()
        globalHelp.assertIsDisplayed()
        assertBesideHint(globalHelp, restore)
        restore.performClick()
        compose.runOnIdle { assertTrue(restored) }
    }

    @Test fun quickAppearanceGroupsCommonBookSettingsAndAppliesEdits() {
        var settings by mutableStateOf(ReaderSettings(background = ReaderBackgroundPresets.yellow))
        compose.setContent {
            MaterialTheme { ReaderAppearanceQuickControls(settings, ReaderAppearanceMode.TEXT, { settings = it }, {}) }
        }
        compose.onNodeWithText("字号").assertIsDisplayed()
        compose.onNodeWithText("亮度").assertDoesNotExist()
        compose.onNodeWithText("紧凑").performClick()
        compose.onNodeWithText("首行缩进").performClick()
        compose.runOnIdle {
            assertTrue(settings.lineSpacingMultiplier < ReaderSettings().lineSpacingMultiplier)
            assertEquals("", settings.paragraphIndent)
        }
        compose.onNodeWithText("间距与边距").performClick()
        compose.onNodeWithTag("reader-spacing-settings").assertExists()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText("排版").assertIsSelected()
        compose.onNodeWithText("翻页").performClick()
        compose.onNodeWithText("字号").assertDoesNotExist()
        compose.onNodeWithText("翻页方式").assertIsDisplayed()
        compose.onNodeWithText("自动翻页间隔").assertExists()
        compose.onNodeWithTag("reader-auto-turn-slower").performScrollTo().performClick()
        compose.onNodeWithText("40 秒").assertIsDisplayed()
        compose.runOnIdle { assertEquals(40, settings.autoTurnIntervalSeconds) }
        compose.onNodeWithTag("reader-auto-turn-faster").performClick()
        compose.onNodeWithText("30 秒").assertIsDisplayed()
        compose.onNodeWithText("单栏").performClick()
        compose.runOnIdle { assertEquals(ReaderColumnMode.SINGLE, settings.columnMode) }
        compose.onNodeWithText("显示").performClick()
        compose.onNodeWithText("亮度").assertIsDisplayed()
        compose.onNodeWithTag("reader-brightness-system").assertIsOn()
        compose.onNodeWithText("夜间模式").performClick()
        compose.runOnIdle { assertTrue(settings.isNightReading()) }
        compose.onNodeWithText("夜间模式").performClick()
        compose.runOnIdle { assertEquals(ReaderBackgroundPresets.yellow, settings.resolvedBackground()) }
    }

    @Test fun comicUsesThreeTabsAndGroupsImageRulesWithDisplaySettings() {
        var settings by mutableStateOf(ReaderSettings())
        var showImageRule by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                ReaderAppearanceQuickControls(
                    settings,
                    ReaderAppearanceMode.COMIC,
                    { settings = it },
                    {},
                    comicImages = { if (showImageRule) Text("当前图片规则") },
                    modifier = Modifier.testTag("comic-quick-settings"),
                )
            }
        }
        val panel = compose.onNodeWithTag("comic-quick-settings")
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertCountEquals(3)
        val readingBounds = panel.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("纵向条漫").performClick()
        compose.runOnIdle { assertEquals(ComicLayoutMode.CONTINUOUS_PAGES, settings.comicLayout) }
        compose.onNodeWithText("每屏页数").assertDoesNotExist()
        assertEquals(readingBounds, panel.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithText("当前图片规则").assertDoesNotExist()
        compose.onNodeWithText("显示").performClick().assertIsSelected()
        val displayBounds = panel.fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { showImageRule = true }
        compose.onNodeWithText("裁切白边").performClick()
        compose.runOnIdle { assertTrue(settings.comicCropBorders) }
        compose.onNodeWithText("当前图片规则").assertIsDisplayed()
        assertEquals(displayBounds, panel.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithText("阅读方向").assertDoesNotExist()
        compose.onNodeWithTag("reader-brightness").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("翻页").performClick()
        compose.onNodeWithText("当前图片规则").assertDoesNotExist()
    }

    @Test fun fullSettingsUsesInlineSizeButtonsAndEnforcesTenToForty() {
        var settings by mutableStateOf(ReaderSettings(textSizeSp = 11f, useDefaultTextSize = false))
        compose.setContent { MaterialTheme { Column { ReaderTypographySettings(settings, { settings = it }) } } }
        compose.onNodeWithTag("reader-font-smaller").performClick()
        compose.onNodeWithTag("reader-font-size").assertTextEquals("10")
        compose.onNodeWithTag("reader-font-smaller").assertIsNotEnabled()
        compose.runOnIdle { settings = settings.copy(textSizeSp = 39f) }
        compose.onNodeWithTag("reader-font-larger").performClick()
        compose.onNodeWithTag("reader-font-size").assertTextEquals("40")
        compose.onNodeWithTag("reader-font-larger").assertIsNotEnabled()
    }

    @Test fun fixedLayoutOnlyOffersPageTurnAndDisplaySettings() {
        compose.setContent {
            MaterialTheme {
                ReaderAppearanceQuickControls(ReaderSettings(), ReaderAppearanceMode.FIXED_EPUB, {}, {})
            }
        }
        compose.onNodeWithText("排版").assertDoesNotExist()
        compose.onNodeWithText("分栏").assertDoesNotExist()
        compose.onNodeWithText("翻页").assertIsSelected()
        compose.onNodeWithText("翻页方式").assertIsDisplayed()
        compose.onNodeWithText("显示").performClick()
        compose.onNodeWithText("阅读背景").assertIsDisplayed()
    }

    @Test fun spacingEditorHasExactlyFiveControlsAndIndentIsOnlyABoolean() {
        compose.setContent { MaterialTheme { ReaderSpacingSheet(ReaderSettings(), {}, {}) } }
        listOf("字间距", "行间距", "段间距", "上下边距", "左右边距").forEach { compose.onNodeWithTag("spacing-$it").assertExists() }
        compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo),
        ).assertCountEquals(5)
        compose.onNodeWithText("段前距").assertDoesNotExist()
    }

    @Test fun builtinBackgroundsAreSeparatedAndTextureSelectionUsesTheFinishedPreset() {
        var settings by mutableStateOf(ReaderSettings())
        compose.setContent {
            MaterialTheme {
                ReaderBackgroundSheet(settings, { settings = it }, emptyList(), { null }, {}, {}, onDismiss = {})
            }
        }
        compose.onNodeWithText("纯色").assertIsDisplayed()
        compose.onNodeWithText("质感").assertIsDisplayed()
        compose.onNodeWithText("羊皮纸").performClick()
        compose.runOnIdle { assertEquals(ReaderBackgroundPresets.parchment, settings.background) }
        compose.onNodeWithText("宣纸").performClick()
        compose.runOnIdle { assertEquals(ReaderBackgroundPresets.xuan, settings.background) }
        compose.onNodeWithText("纹理强度").assertDoesNotExist()
        compose.onNodeWithText("添加图片").assertExists()
    }

    @Test fun customImageEntryIsAButtonAndTheSelectedImageCanBeRemoved() {
        var settings by mutableStateOf(ReaderSettings())
        val image = ReaderImageAsset("0123456789abcdef", "山景", 100, 10, 10)
        var deleted: String? = null
        compose.setContent {
            MaterialTheme {
                ReaderBackgroundSheet(
                    settings,
                    { settings = it },
                    listOf(image),
                    { null },
                    {},
                    { deleted = it },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("自定义图片").assertIsDisplayed()
        compose.onNodeWithTag("reader-import-background").assertIsDisplayed()
        compose.onNodeWithText("还没有自定义图片，可从相册选择一张作为阅读背景。").assertDoesNotExist()
        compose.onNodeWithText("山景").performClick()
        compose.runOnIdle { assertEquals("image-0123456789abcdef", settings.background?.id) }
        compose.onNodeWithText("使用中").assertIsDisplayed()
        compose.onNodeWithText("删除").performClick()
        compose.runOnIdle { assertEquals("0123456789abcdef", deleted) }
    }

    @Test fun epubTypographyAlwaysAvailableWithoutPublisherOrInlineFontChoice() {
        var settings by mutableStateOf(ReaderSettings())
        compose.setContent {
            MaterialTheme {
                ReaderAppearanceQuickControls(settings, ReaderAppearanceMode.EPUB_REFLOW, {
                    settings =
                        it
                }, {})
            }
        }
        compose.onNodeWithText("A+").assertIsEnabled()
        compose.onNodeWithTag("publisher-styles").assertDoesNotExist()
        compose.onNodeWithText("使用图书内置样式").assertDoesNotExist()
        compose.onNodeWithText("切换字体 ›").assertDoesNotExist()
    }
}
