package io.shenread.feature.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.shenread.core.epub.EpubSession
import io.shenread.core.ui.component.ReaderImageActions

@Composable
internal fun EpubImageDialog(session: EpubSession) {
    val image by session.image.collectAsState()
    val selected = image ?: return
    ReaderImageActions(
        selected.href,
        selected.title,
        { session.copyImage(selected.href, it) },
        onDismiss = session::dismissImage,
    )
}
