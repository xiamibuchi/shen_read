package io.shenread.feature.source.navigation

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import io.shenread.core.ui.component.PageBackHandler
import io.shenread.feature.source.subscription.SubscriptionsScreen

fun NavController.navigateToSubscriptions(articleId: String? = null) = navigate(SubscriptionsRoute(articleId))
fun NavGraphBuilder.subscriptionsScreen(
    onBack: () -> Unit,
    onRuleSubscriptions: () -> Unit,
    onLogin: (String) -> Unit = {},
    readerTools: @androidx.compose.runtime.Composable (io.shenread.core.model.source.SubscriptionArticle) -> Unit = {},
    onSyncSettings: () -> Unit = {},
) {
    composable<SubscriptionsRoute> {
        PageBackHandler(onBack)
        SubscriptionsScreen(
            onBack,
            onRuleSubscriptions,
            onLogin = onLogin,
            readerTools = readerTools,
            onSyncSettings = onSyncSettings,
        )
    }
}
