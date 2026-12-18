package io.shenread.feature.bookinfo.navigation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavOptions
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.navigation.toRoute
import io.shenread.core.designsystem.component.CoverWindowAnimation
import io.shenread.core.model.book.BookId
import io.shenread.core.ui.component.PageBackHandler
import io.shenread.feature.bookinfo.BookInfoScreen
import io.shenread.feature.bookinfo.BookSourceSwitchScreen

fun NavController.navigateToBookInfo(bookId: BookId, navOptions: NavOptions? = null) =
    navigate(route = BookInfoRoute(bookId.value), navOptions = navOptions)

fun NavController.navigateToSourceSwitch(bookId: BookId) = navigate(BookInfoRoute(bookId.value, sourceOnly = true))

fun NavController.navigateToReaderBookInfo(bookId: BookId, sourceOnly: Boolean = false) =
    navigate(ReaderBookInfoRoute(bookId.value, sourceOnly))

fun NavGraphBuilder.readerBookInfoScreen(
    onBack: () -> Unit,
    onSourceSwitched: (BookId) -> Unit,
    onDownloads: () -> Unit = {},
) {
    dialog<ReaderBookInfoRoute>(
        dialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        CoverWindowAnimation()
        val window = generateSequence(LocalView.current.parent) { it.parent }
            .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
        val lightBars = MaterialTheme.colorScheme.surface.luminance() > .5f
        SideEffect {
            window?.let {
                val controller = androidx.core.view.WindowCompat.getInsetsController(it, it.decorView)
                controller.isAppearanceLightStatusBars = lightBars
                controller.isAppearanceLightNavigationBars = lightBars
            }
        }
        if (it.toRoute<ReaderBookInfoRoute>().sourceOnly) {
            BookSourceSwitchScreen(onBack, onSourceSwitched)
        } else {
            BookInfoScreen(
                onBack = onBack,
                onRead = { onBack() },
                onSourceSwitched = onSourceSwitched,
                onDownloads = onDownloads,
            )
        }
    }
}

fun NavGraphBuilder.bookInfoScreen(
    onBack: () -> Unit,
    onRead: (BookId) -> Unit,
    /** 换源保持书籍身份，调用方决定返回书架还是重新载入阅读器。 */
    onSourceSwitched: (BookId) -> Unit,
    onDownloads: () -> Unit = {},
) {
    composable<BookInfoRoute> {
        PageBackHandler(onBack)
        if (it.toRoute<BookInfoRoute>().sourceOnly) {
            BookSourceSwitchScreen(onBack, onSourceSwitched)
        } else {
            BookInfoScreen(
                onBack = onBack,
                onRead = onRead,
                onSourceSwitched = onSourceSwitched,
                onDownloads = onDownloads,
            )
        }
    }
}
