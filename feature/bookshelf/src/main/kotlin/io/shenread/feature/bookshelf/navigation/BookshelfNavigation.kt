package io.shenread.feature.bookshelf.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import io.shenread.core.model.book.BookId
import io.shenread.feature.bookshelf.BookshelfScreen

fun NavGraphBuilder.bookshelfScreen(
    onBookClick: (BookId) -> Unit,
    onSearchClick: () -> Unit,
    onSourceClick: () -> Unit,
    onReadBook: (BookId) -> Unit = onBookClick,
    onSwitchSource: (BookId) -> Unit = {},
    onDownloadsClick: () -> Unit = {},
    biometricAvailable: Boolean = false,
    onBiometricRequest: (Boolean, () -> Unit) -> Unit = { _, _ -> },
) {
    composable<BookshelfRoute> {
        io.shenread.core.designsystem.component.RootPage(index = 0) {
            BookshelfScreen(
                onBookClick = onBookClick,
                onSearchClick = onSearchClick,
                onSourceClick = onSourceClick,
                onReadBook = onReadBook,
                onSwitchSource = onSwitchSource,
                onDownloadsClick = onDownloadsClick,
                biometricAvailable = biometricAvailable,
                onBiometricRequest = onBiometricRequest,
            )
        }
    }
}
