package io.shenread.app

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.shenread.app.navigation.PageNavHost
import io.shenread.core.ui.component.PageBackHandler
import io.shenread.feature.bookshelf.navigation.BookshelfRoute
import io.shenread.feature.explore.navigation.ExploreRoute
import io.shenread.feature.reader.navigation.ReaderRoute
import io.shenread.feature.settings.navigation.SettingsRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Sample intermediate frames, including the gesture path that has separate library defaults. */
class PageNavigationAnimationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var navController: NavHostController

    @Test fun rootTabsReplaceEachOtherWithoutMovingInEitherDirection() = withReaderSystemAnimations {
        showHost()
        listOf(ExploreRoute, SettingsRoute).forEach { route ->
            compose.runOnIdle { navController.navigate(route) }
            compose.mainClock.advanceTimeBy(64)
            assertStationary(if (route == ExploreRoute) "explore" else "settings")
            assertCenterColor(if (route == ExploreRoute) Color.Green else Color.Yellow)
        }
        compose.runOnIdle { navController.popBackStack() }
        compose.mainClock.advanceTimeBy(64)
        assertStationary("explore")
        assertCenterColor(Color.Green)
        compose.runOnIdle { navController.popBackStack() }
        compose.mainClock.advanceTimeBy(64)
        assertStationary("shelf")
        assertCenterColor(Color.White)
    }

    @Test fun pageCoversFromRightAndOrdinaryBackUncoversStationaryShelf() = withReaderSystemAnimations {
        showHost()
        compose.runOnIdle { navController.navigate(ReaderRoute("animation-test")) }
        compose.mainClock.advanceTimeBy(80)
        assertMovingPage()
        compose.mainClock.advanceTimeBy(300)
        assertStationary("reader")
        compose.runOnIdle { navController.popBackStack() }
        compose.mainClock.advanceTimeBy(80)
        assertMovingPage()
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithTag("reader").assertDoesNotExist()
        assertStationary("shelf")
    }

    @Test fun backGestureKeepsPageStillUntilCompletedAndCancellationDoesNotNavigate() = withReaderSystemAnimations {
        showHost()
        compose.runOnIdle { navController.navigate(ReaderRoute("animation-test")) }
        compose.mainClock.advanceTimeBy(300)
        listOf(BackEventCompat.EDGE_LEFT, BackEventCompat.EDGE_RIGHT).forEach { edge ->
            compose.runOnIdle {
                compose.activity.onBackPressedDispatcher.dispatchOnBackStarted(backEvent(0f, edge))
            }
            compose.mainClock.advanceTimeBy(32)
            listOf(.1f, .5f, .95f).forEach { progress ->
                compose.runOnIdle {
                    compose.activity.onBackPressedDispatcher.dispatchOnBackProgressed(backEvent(progress, edge))
                }
                compose.mainClock.advanceTimeBy(32)
                assertStationary("reader")
                assertCenterColor(Color.Blue)
            }
            assertTrue(navController.currentDestination?.route?.contains("ReaderRoute") == true)
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
            compose.mainClock.advanceTimeBy(400)
            assertStationary("reader")
        }
        compose.runOnIdle {
            compose.activity.onBackPressedDispatcher.dispatchOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeBy(32)
        compose.runOnIdle {
            compose.activity.onBackPressedDispatcher.dispatchOnBackProgressed(backEvent(.5f, BackEventCompat.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeBy(32)
        assertStationary("reader")
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(80)
        assertMovingPage()
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithTag("reader").assertDoesNotExist()
        assertStationary("shelf")
    }

    @Test fun localBackActionsTakePrecedenceOverPageNavigation() = withReaderSystemAnimations {
        var handled = 0
        showHost { handled++ }
        compose.runOnIdle { navController.navigate(ReaderRoute("animation-test")) }
        compose.mainClock.advanceTimeBy(300)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(300)
        assertEquals(1, handled)
        assertStationary("reader")
    }

    private fun showHost(onReaderBack: (() -> Unit)? = null) {
        compose.setContent {
            navController = rememberNavController()
            PageNavHost(navController, modifier = Modifier.fillMaxSize().testTag("page-host")) {
                composable<BookshelfRoute> { Page("shelf", Color.White) }
                composable<ExploreRoute> { Page("explore", Color.Green) }
                composable<SettingsRoute> { Page("settings", Color.Yellow) }
                composable<ReaderRoute> {
                    PageBackHandler { navController.popBackStack() }
                    BackHandler(enabled = onReaderBack != null) { onReaderBack?.invoke() }
                    Page("reader", Color.Blue)
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun assertStationary(tag: String) {
        val host = compose.onNodeWithTag("page-host").getUnclippedBoundsInRoot()
        assertEquals(host, compose.onNodeWithTag(tag).getUnclippedBoundsInRoot())
    }

    private fun assertMovingPage() {
        val host = compose.onNodeWithTag("page-host").getUnclippedBoundsInRoot()
        val reader = compose.onNodeWithTag("reader").getUnclippedBoundsInRoot()
        assertTrue("Reader must slide to the right", reader.left > host.left && reader.left < host.right)
        assertEquals(host.width.value, reader.width.value, .01f)
        assertEquals(host.height.value, reader.height.value, .01f)
        assertEquals(host.top.value, reader.top.value, .01f)
        assertStationary("shelf")
    }

    private fun assertCenterColor(color: Color) {
        val image = compose.onNodeWithTag("page-host").captureToImage()
        assertEquals(color, image.toPixelMap()[image.width / 2, image.height / 2])
    }

    private fun backEvent(progress: Float, edge: Int) = BackEventCompat(0f, 100f, progress, edge)
}

@Composable
private fun Page(tag: String, color: Color) {
    Box(Modifier.fillMaxSize().background(color).testTag(tag))
}
