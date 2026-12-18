package io.shenread.app.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import io.shenread.core.designsystem.theme.ShenMotion
import io.shenread.feature.bookshelf.navigation.BookshelfRoute
import io.shenread.feature.explore.navigation.ExploreRoute
import io.shenread.feature.settings.navigation.SettingsRoute

/** Root tabs switch immediately; pages cover the stationary destination underneath. */
@Composable
internal fun PageNavHost(
    navController: NavHostController,
    startDestination: Any = BookshelfRoute,
    modifier: Modifier = Modifier,
    builder: NavGraphBuilder.() -> Unit,
) {
    NavHost(
        navController = navController,
        startDestination = startDestination,
        enterTransition = {
            if (isRootSwitch()) {
                EnterTransition.None
            } else {
                slideInHorizontally(tween(ShenMotion.PageMs)) { it }
            }
        },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { pageCoverExit() },
        predictivePopEnterTransition = { EnterTransition.None },
        predictivePopExitTransition = { pageCoverExit() },
        modifier = modifier,
        builder = builder,
    )
}

private fun AnimatedContentTransitionScope<NavBackStackEntry>.pageCoverExit(): ExitTransition = if (isRootSwitch()) {
    ExitTransition.None
} else {
    slideOutHorizontally(tween(ShenMotion.PageMs)) { it }
}

private fun AnimatedContentTransitionScope<NavBackStackEntry>.isRootSwitch(): Boolean =
    initialState.destination.isRootPage() && targetState.destination.isRootPage()

private fun NavDestination.isRootPage(): Boolean =
    hasRoute<BookshelfRoute>() || hasRoute<ExploreRoute>() || hasRoute<SettingsRoute>()
