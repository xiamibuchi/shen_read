package io.shenread.feature.source.login

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavOptions
import androidx.navigation.compose.composable
import io.shenread.core.ui.component.PageBackHandler

/** 打开登录页。 */
fun NavController.navigateToLogin(sourceUrl: String, navOptions: NavOptions? = null) =
    navigate(route = LoginRoute(sourceUrl), navOptions = navOptions)

fun NavGraphBuilder.loginScreen(onBack: () -> Unit) {
    composable<LoginRoute> {
        PageBackHandler(onBack)
        LoginScreen(onBack = onBack)
    }
}
