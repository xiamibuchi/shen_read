package io.shenread.feature.replace.navigation

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavOptions
import androidx.navigation.compose.composable
import io.shenread.core.ui.component.PageBackHandler
import io.shenread.feature.replace.ReplaceScreen

fun NavController.navigateToReplace(navOptions: NavOptions? = null) =
    navigate(route = ReplaceRoute, navOptions = navOptions)

fun NavGraphBuilder.replaceScreen(onBack: () -> Unit) {
    composable<ReplaceRoute> {
        PageBackHandler(onBack)
        ReplaceScreen(onBack = onBack)
    }
}
