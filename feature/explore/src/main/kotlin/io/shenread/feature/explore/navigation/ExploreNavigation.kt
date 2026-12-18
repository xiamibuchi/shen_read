package io.shenread.feature.explore.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import io.shenread.core.ui.component.PageBackHandler
import io.shenread.feature.explore.ExploreBooksScreen
import io.shenread.feature.explore.ExploreScreen

fun NavController.navigateToExploreBooks(sourceUrl: String, title: String, groupUrl: String) =
    navigate(ExploreBooksRoute(sourceUrl, title, groupUrl))

fun NavGraphBuilder.exploreScreen(
    onBack: () -> Unit,
    onOpenCategory: (String, String, String) -> Unit = { _, _, _ ->
    },
    onOpenSource: () -> Unit = {},
    onSubscriptions: () -> Unit = {},
    searchContent: (@Composable (active: Boolean) -> Unit)? = null,
    onManageSource: (String, Boolean) -> Unit = { _, _ -> },
    biometricAvailable: Boolean = false,
    onBiometricRequest: (Boolean, () -> Unit) -> Unit = { _, _ -> },
) {
    composable<ExploreRoute> {
        PageBackHandler(onBack)
        io.shenread.core.designsystem.component.RootPage(index = 1) {
            ExploreScreen(
                onBack = onBack,
                onOpenCategory = onOpenCategory,
                onOpenSource = onOpenSource,
                onSubscriptions = onSubscriptions,
                searchContent = searchContent,
                onManageSource = onManageSource,
                biometricAvailable = biometricAvailable,
                onBiometricRequest = onBiometricRequest,
            )
        }
    }
}

fun NavGraphBuilder.exploreBooksScreen(
    onBack: () -> Unit,
    onBook: (io.shenread.core.model.book.BookId) -> Unit = {},
    onManageSource: (String, Boolean) -> Unit = { _, _ -> },
) {
    composable<ExploreBooksRoute> {
        PageBackHandler(onBack)
        ExploreBooksScreen(onBack = onBack, onBook = onBook, onManageSource = onManageSource)
    }
}
