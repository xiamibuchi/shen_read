package io.shenread.feature.reader.navigation

import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavOptions
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import io.shenread.core.model.book.BookId
import io.shenread.core.ui.component.PageBackHandler
import io.shenread.feature.reader.LocalReaderDictionaryManagement
import io.shenread.feature.reader.LocalReaderTranslationService
import io.shenread.feature.reader.ReaderScreen
import io.shenread.feature.reader.media.BookMediaService

fun NavController.navigateToReader(bookId: BookId, chapterIndex: Int = -1, navOptions: NavOptions? = null) =
    navigate(route = ReaderRoute(bookId.value, chapterIndex), navOptions = navOptions)

fun NavGraphBuilder.readerScreen(
    onOpenReplaceRules: () -> Unit,
    onBookInfo: (BookId) -> Unit = {},
    onSwitchSource: (BookId) -> Unit = {},
    onBack: () -> Unit = {},
    onDownloads: () -> Unit = {},
    onTranslationService: (() -> Unit)? = null,
    onDictionaryManagement: (() -> Unit)? = null,
) {
    composable<ReaderRoute> { entry ->
        val id = entry.toRoute<ReaderRoute>().bookId
        LifecycleStartEffect(id) {
            BookMediaService.returnToPlaybackPage(id)
            onStopOrDispose {}
        }
        PageBackHandler(onBack)
        CompositionLocalProvider(
            LocalReaderTranslationService provides onTranslationService,
            LocalReaderDictionaryManagement provides onDictionaryManagement,
        ) {
            ReaderScreen(
                onOpenReplaceRules = onOpenReplaceRules,
                onBookInfo = onBookInfo,
                onSwitchSource = onSwitchSource,
                onBack = onBack,
                onDownloads = onDownloads,
            )
        }
    }
}
