@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.app

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.BackEventCompat
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.app.navigation.ShenReadNavHost
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.feature.bookshelf.navigation.BookshelfRoute
import io.shenread.feature.explore.navigation.ExploreRoute
import io.shenread.feature.settings.SettingsSection
import io.shenread.feature.settings.navigation.SettingsRoute
import io.shenread.feature.settings.navigation.SettingsSectionRoute
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Actual root controls and all seven actual settings pages; inspect frames, not just destinations. */
@HiltAndroidTest
class RootAndSettingsMotionWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun everyRootPairSwitchesImmediatelyAndRepeatedTapsKeepOneRoot() = withApp { _, nav ->
        val titles = listOf("书架", "发现", "设置")
        val bar = activeTabs()
        compose.mainClock.autoAdvance = false
        // Six directed pairs: 0→1, 1→2, 2→0, 0→2, 2→1, 1→0.
        listOf(1, 2, 0, 2, 1, 0).forEachIndexed { at, target ->
            compose.onNode(hasTestTag("root-tab-$target") and isEnabled()).performClick()
            compose.mainClock.advanceTimeBy(64)
            assertRoot(nav, target)
            val title = compose.onNode(
                hasText(titles[target]) and
                    !hasTestTag("root-tab-$target") and !hasAnyAncestor(hasTestTag("root-tab-$target")),
            )
            val early = title.getUnclippedBoundsInRoot()
            assertEquals(bar, activeTabs())
            saveFrame("root-$at-to-$target")
            compose.mainClock.advanceTimeBy(300)
            assertEquals("Root title moved after the direct switch", early, title.getUnclippedBoundsInRoot())
        }
        // Use the live frame clock for consecutive input; a frozen clock starves old-node disposal.
        compose.mainClock.autoAdvance = true
        repeat(3) {
            listOf(1, 2, 0).forEach { target ->
                compose.onNode(hasTestTag("root-tab-$target") and isEnabled()).performClick()
                compose.waitForIdle()
                assertRoot(nav, target)
                assertEquals(bar, activeTabs())
            }
        }
        assertNull("Root taps accumulated duplicate pages", nav.previousBackStackEntry)
    }

    @Test fun everySettingsPageCoversAndUncoversWithTheToolbarBack() = withApp { _, nav ->
        selectSettings()
        SettingsSection.entries.forEach { section ->
            val tabBounds = tabs()
            val resting = enterSection(nav, section, tabBounds)
            compose.onNodeWithContentDescription("返回设置").performClick()
            compose.mainClock.advanceTimeBy(80)
            assertMovingBack(resting, tabBounds)
            saveFrame(section.name + "-toolbar-exit")
            finishExit(nav)
        }
    }

    @Test fun everySettingsPageUsesTheSameMotionForTheSystemBackKey() = withApp { _, nav ->
        selectSettings()
        SettingsSection.entries.forEach { section ->
            val tabBounds = tabs()
            val resting = enterSection(nav, section, tabBounds)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.mainClock.advanceTimeBy(80)
            assertMovingBack(resting, tabBounds)
            finishExit(nav)
        }
    }

    @Test fun everySettingsPageCanCancelBothEdgeGesturesAndThenReturn() = withApp { activity, nav ->
        selectSettings()
        SettingsSection.entries.forEach { section ->
            val tabBounds = tabs()
            val resting = enterSection(nav, section, tabBounds)
            listOf(BackEventCompat.EDGE_LEFT, BackEventCompat.EDGE_RIGHT).forEach { edge ->
                activity.onActivity { it.onBackPressedDispatcher.dispatchOnBackStarted(event(0f, edge)) }
                compose.mainClock.advanceTimeBy(32)
                activity.onActivity { it.onBackPressedDispatcher.dispatchOnBackProgressed(event(.5f, edge)) }
                compose.mainClock.advanceTimeBy(32)
                assertMovingBack(resting, tabBounds)
                if (edge == BackEventCompat.EDGE_LEFT) saveFrame(section.name + "-gesture-mid")
                activity.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
                compose.mainClock.advanceTimeBy(400)
                assertBounds(resting, backBounds())
                assertEquals(section.name, nav.currentBackStackEntry!!.toRoute<SettingsSectionRoute>().section)
            }
            activity.onActivity {
                it.onBackPressedDispatcher.dispatchOnBackStarted(event(0f, BackEventCompat.EDGE_LEFT))
            }
            compose.mainClock.advanceTimeBy(32)
            activity.onActivity {
                it.onBackPressedDispatcher.dispatchOnBackProgressed(event(.5f, BackEventCompat.EDGE_LEFT))
            }
            compose.mainClock.advanceTimeBy(32)
            activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            finishExit(nav)
        }
    }

    @Test fun deeperManagementPagesCoverAndReturnToTheirOwnSettingsCategory() = withApp { _, nav ->
        selectSettings()
        listOf(
            SettingsSection.SOURCES to "书源管理与导入导出",
            SettingsSection.SOURCES to "替换规则与导入导出",
            SettingsSection.DOWNLOADS to "下载管理",
        ).forEachIndexed { at, (section, entry) ->
            val tabBounds = tabs()
            val parent = enterSection(nav, section, tabBounds)
            compose.onNodeWithText(entry).performClick()
            compose.mainClock.advanceTimeBy(80)
            val moving = compose.onNodeWithContentDescription("返回").getUnclippedBoundsInRoot()
            assertBounds(parent, backBounds())
            saveFrame("deep-$at-enter")
            compose.mainClock.advanceTimeBy(320)
            val resting = compose.onNodeWithContentDescription("返回").getUnclippedBoundsInRoot()
            assertTrue(moving.left > resting.left)
            assertSize(resting, moving)
            compose.onNodeWithContentDescription("返回设置").assertDoesNotExist()
            compose.onNodeWithContentDescription("返回").performClick()
            compose.mainClock.advanceTimeBy(80)
            val exiting = compose.onNodeWithContentDescription("返回").getUnclippedBoundsInRoot()
            assertTrue(exiting.left > resting.left)
            assertSize(resting, exiting)
            assertBounds(parent, backBounds())
            saveFrame("deep-$at-exit")
            compose.mainClock.advanceTimeBy(400)
            assertEquals(section.name, nav.currentBackStackEntry!!.toRoute<SettingsSectionRoute>().section)
            compose.onNodeWithContentDescription("返回设置").performClick()
            finishExit(nav)
        }
    }

    private fun withApp(action: (ActivityScenario<MainActivity>, NavHostController) -> Unit) =
        withReaderSystemAnimations {
            wakeReaderTestDevice()
            hilt.inject()
            initializeTestWorkManager(instrumentation.targetContext)
            try {
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    lateinit var nav: NavHostController
                    activity.onActivity { host ->
                        host.setContent {
                            ShenReadTheme {
                                val controller = rememberNavController()
                                SideEffect { nav = controller }
                                ShenReadNavHost(Modifier.testTag("motion-host"), controller)
                            }
                        }
                    }
                    compose.waitUntil(20_000) { hasTag("root-tab-0") }
                    compose.waitForIdle()
                    action(activity, nav)
                }
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }

    private fun selectSettings() {
        compose.onNodeWithTag("root-tab-2").performClick()
        compose.onNodeWithTag("settings-section-READING").assertExists()
    }

    private fun enterSection(nav: NavHostController, section: SettingsSection, tabBounds: List<DpRect>): DpRect {
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("settings-section-" + section.name).performScrollTo()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("settings-section-" + section.name).performClick()
        compose.mainClock.advanceTimeBy(80)
        assertEquals(section.name, nav.currentBackStackEntry!!.toRoute<SettingsSectionRoute>().section)
        val moving = backBounds()
        assertEquals(tabBounds, tabs())
        saveFrame(section.name + "-enter")
        compose.mainClock.advanceTimeBy(320)
        val resting = backBounds()
        assertTrue("Settings page did not enter from the right", moving.left > resting.left)
        assertSize(resting, moving)
        compose.onNodeWithTag("root-tab-2").assertDoesNotExist()
        return resting
    }

    private fun assertMovingBack(resting: DpRect, tabBounds: List<DpRect>) {
        val moving = backBounds()
        assertTrue("Settings page did not slide right on return", moving.left > resting.left)
        assertTrue(
            "Settings page already vanished",
            moving.left < compose.onNodeWithTag("motion-host").getUnclippedBoundsInRoot().right,
        )
        assertSize(resting, moving)
        assertEquals("Underlying root navigation moved", tabBounds, tabs())
    }

    private fun finishExit(nav: NavHostController) {
        compose.mainClock.advanceTimeBy(400)
        assertTrue(nav.currentDestination?.hasRoute<SettingsRoute>() == true)
        compose.onNodeWithContentDescription("返回设置").assertDoesNotExist()
        compose.onNodeWithTag("root-tab-2").assertIsSelected().assertIsEnabled()
        compose.mainClock.autoAdvance = true
    }

    private fun assertRoot(nav: NavHostController, target: Int) {
        val destination = nav.currentDestination!!
        assertTrue(
            when (target) {
                0 -> destination.hasRoute<BookshelfRoute>()
                1 -> destination.hasRoute<ExploreRoute>()
                else -> destination.hasRoute<SettingsRoute>()
            },
        )
        (0..2).forEach { at ->
            val tab = compose.onNode(hasTestTag("root-tab-$at") and isEnabled()).assertIsEnabled()
            if (at == target) tab.assertIsSelected() else tab.assertIsNotSelected()
        }
    }

    private fun backBounds() = compose.onNodeWithContentDescription("返回设置").getUnclippedBoundsInRoot()
    private fun tabs() = (0..2).map { compose.onNodeWithTag("root-tab-$it").getUnclippedBoundsInRoot() }

    // AnimatedContent can retain a disabled old root for a frame even with no motion.
    private fun activeTabs() = (0..2).map {
        compose.onNode(hasTestTag("root-tab-$it") and isEnabled()).getUnclippedBoundsInRoot()
    }
    private fun hasTag(tag: String) =
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    private fun event(progress: Float, edge: Int) = BackEventCompat(0f, 100f, progress, edge)

    private fun assertBounds(expected: DpRect, actual: DpRect) {
        assertEquals(expected.left.value, actual.left.value, .05f)
        assertEquals(expected.top.value, actual.top.value, .05f)
        assertSize(expected, actual)
    }

    private fun assertSize(expected: DpRect, actual: DpRect) {
        assertEquals("Page scaled horizontally", expected.width.value, actual.width.value, .05f)
        assertEquals("Page scaled vertically", expected.height.value, actual.height.value, .05f)
    }

    private fun saveFrame(name: String) {
        val file = File(instrumentation.targetContext.filesDir, "root-settings-motion/$name.png")
        file.parentFile?.mkdirs()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
