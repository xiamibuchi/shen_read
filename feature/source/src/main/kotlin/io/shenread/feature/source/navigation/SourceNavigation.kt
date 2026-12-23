package io.shenread.feature.source.navigation

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavOptions
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import io.shenread.core.ui.component.PageBackHandler
import io.shenread.feature.source.SourceScreen

fun NavController.navigateToSource(navOptions: NavOptions? = null, sourceUrl: String? = null, check: Boolean = false) =
    navigate(route = SourceRoute(sourceUrl, check), navOptions = navOptions)

fun NavGraphBuilder.sourceScreen(onBack: () -> Unit, onLogin: (String) -> Unit) {
    composable<SourceRoute> { entry ->
        val route = entry.toRoute<SourceRoute>()
        PageBackHandler(onBack)
        SourceScreen(
            onBack = onBack,
            onLogin = onLogin,
            sourceUrl = route.sourceUrl,
            openCheck = route.check,
        )
    }
}
