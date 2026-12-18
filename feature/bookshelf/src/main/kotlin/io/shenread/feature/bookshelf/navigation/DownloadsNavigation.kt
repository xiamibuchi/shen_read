package io.shenread.feature.bookshelf.navigation

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import io.shenread.core.ui.component.PageBackHandler
import io.shenread.feature.bookshelf.downloads.DownloadsScreen
fun NavController.navigateToDownloads() = navigate(DownloadsRoute)

fun NavGraphBuilder.downloadsScreen(onBack: () -> Unit, onRead: (String, Int) -> Unit = { _, _ -> }) {
    composable<DownloadsRoute> {
        PageBackHandler(onBack)
        DownloadsScreen(onBack, onRead = onRead)
    }
}
