package io.shenread.feature.bookinfo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.model.book.BookId
import io.shenread.core.ui.component.ErrorContent
import io.shenread.core.ui.component.LoadingContent

/** 书架、阅读页共用的直接换源入口，不经过详情页。 */
@Composable
fun BookSourceSwitchScreen(
    onBack: () -> Unit,
    onSourceSwitched: (BookId) -> Unit,
    viewModel: BookInfoViewModel = hiltViewModel(),
) {
    val bookState by viewModel.uiState.collectAsStateWithLifecycle()
    val state by viewModel.sourceState.collectAsStateWithLifecycle()
    var requested by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { viewModel.switched.collect(onSourceSwitched) }
    LaunchedEffect(bookState) {
        if (bookState is BookInfoUiState.Success && !requested) {
            requested = true
            viewModel.onFindAlternatives()
        }
    }
    Box(Modifier.fillMaxSize()) {
        when (val current = bookState) {
            BookInfoUiState.Loading -> LoadingContent()

            BookInfoUiState.Deleted -> ErrorContent("书籍已删除，请返回书架")

            is BookInfoUiState.Error -> ErrorContent(current.message)

            is BookInfoUiState.Success -> {
                if (current.book.isLocal) {
                    Text("本地书籍无需换源")
                } else {
                    SourceSwitchSheet(
                        state,
                        viewModel::onSourceChosen,
                        onDismiss = {
                            viewModel.onDismissSourceSheet()
                            onBack()
                        },
                        onRetry = viewModel::onRefreshAlternatives,
                        currentSource = current.book.origin,
                    )
                }
            }
        }
    }
}
