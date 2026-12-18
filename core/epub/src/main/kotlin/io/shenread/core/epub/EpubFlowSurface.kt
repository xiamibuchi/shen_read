package io.shenread.core.epub

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.fragment.compose.AndroidFragment
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.settings.ReaderSettings

/** Native continuous adapter. The Compose owner only supplies settings and business callbacks. */
@Composable
internal fun EpubFlowSurface(
    session: ReadiumSession,
    initial: EpubLocation?,
    settings: ReaderSettings,
    resources: EpubAppearanceResources,
    onLocation: (EpubLocation) -> Unit,
    modifier: Modifier,
    onLookup: ((String) -> Unit)?,
    onEdit: ((EpubLocation) -> Unit)?,
    onRenderState: (EpubRenderState) -> Unit = {},
) {
    var host by remember(session) { mutableStateOf<EpubFlowFragment?>(null) }
    var ready by remember(session) { mutableStateOf(false) }
    var hasRendered by remember(session) { mutableStateOf(false) }
    val publish by rememberUpdatedState(onLocation)
    val lookup by rememberUpdatedState(onLookup)
    val edit by rememberUpdatedState(onEdit)
    val report by rememberUpdatedState(onRenderState)
    val note by session.note.collectAsState()
    val image by session.image.collectAsState()
    key(session) {
        AndroidFragment<EpubFlowFragment>(
            modifier.testTag("epub-continuous-" + if (ready) "ready" else "loading"),
            maxLifecycle = epubRenderMaxLifecycle(),
            onUpdate = { host = it },
        )
    }
    SideEffect {
        host?.takeIf { it.view != null }?.bind(
            session, initial, settings, resources,
            onLocation = { publish(it) }, onLookup = lookup?.let { { text -> lookup?.invoke(text) } },
            onEdit = edit?.let { { location -> edit?.invoke(location) } },
            blocked = note != null || image != null,
            onReady = {
                ready = it
                if (it) hasRendered = true
                report(
                    when {
                        it -> EpubRenderState.Ready
                        hasRendered -> EpubRenderState.ChapterNotice("正在打开目标章节…")
                        else -> EpubRenderState.Loading
                    },
                )
            },
            onError = { message, retry ->
                ready = hasRendered
                report(
                    if (hasRendered) {
                        EpubRenderState.ChapterNotice(message, retry)
                    } else {
                        EpubRenderState.Error(message, retry)
                    },
                )
            },
        )
    }
}
