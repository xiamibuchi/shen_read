package io.shenread.feature.search.navigation

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavOptions
import androidx.navigation.compose.composable
import io.shenread.core.ui.component.PageBackHandler
import io.shenread.feature.search.SearchScreen

fun NavController.navigateToSearch(navOptions: NavOptions? = null) =
    navigate(route = SearchRoute, navOptions = navOptions)

fun NavGraphBuilder.searchScreen(onBack: () -> Unit, onBook: (io.shenread.core.model.book.BookId) -> Unit = {}) {
    composable<SearchRoute> {
        PageBackHandler(onBack)
        SearchScreen(onBack = onBack, onBook = onBook)
    }
}
