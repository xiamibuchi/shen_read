package io.shenread.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.domain.usecase.BookIntakeCoordinator
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookIntakeAction
import io.shenread.core.model.book.BookIntakeChoice
import io.shenread.core.ui.component.BookIntakeDialog

@Composable
internal fun BookIntakeHost(coordinator: BookIntakeCoordinator, openBook: (BookId) -> Unit) {
    val request by coordinator.request.collectAsStateWithLifecycle()
    request?.let { prompt ->
        BookIntakeDialog(
            prompt,
            choose = { coordinator.select(prompt.token, it) },
            openBook = { id ->
                if (coordinator.select(prompt.token, BookIntakeChoice(BookIntakeAction.OPEN_EXISTING, id))) openBook(id)
            },
        )
    }
}
