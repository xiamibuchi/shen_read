package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.*
import io.shenread.feature.reader.media.BookMediaService

@Composable
internal fun BodyReaderContent(
    content: ChapterContent,
    viewModel: ReaderViewModel,
    onOpenToc: () -> Unit,
    onMore: () -> Unit,
) {
    if (content.body.fixedPage() != null) {
        FixedBodyReader(content, viewModel, onOpenToc, onMore)
        return
    }
    val mediaBody = content.body as? ChapterBody.Media
    if (mediaBody?.video == true) {
        VideoChapterScreen(content, viewModel, onOpenToc, onMore)
        return
    }
    val imageBody = content.body as? ChapterBody.Images
    if (imageBody != null) {
        ImageChapter(imageBody, content, viewModel)
        return
    }
    val chrome = LocalReaderChrome.current
    val media = content.body is ChapterBody.Media
    val chapters by viewModel.chapters.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                viewModel.flushPosition()
                chrome.requestBack()
            }, modifier = Modifier.testTag("body-reader-back")) {
                ShenIcon(ShenIcon.BACK, null, Modifier.size(20.dp))
                Text("返回")
            }
            if (!media || chapters.count { !it.isVolume } > 1) {
                TextButton(onClick = onOpenToc) { Text(if (media) "选集" else "目录") }
            }
            Text(content.chapter.title, Modifier.weight(1f), maxLines = 2)
            TextButton(onClick = onMore) { Text("更多") }
        }
        Box(Modifier.weight(1f)) {
            val pdf = content.body as? ChapterBody.Pdf
            if (pdf != null) {
                LocalPdfPage(pdf, viewModel)
            } else {
                key(content.chapter.bookId, content.chapter.index) {
                    OtherChapterBody(content, viewModel)
                }
            }
        }
        if (!media) BodyChapterNavigation(content, viewModel)
    }
}

@Composable
private fun FixedBodyReader(
    content: ChapterContent,
    viewModel: ReaderViewModel,
    onOpenToc: () -> Unit,
    onMore: () -> Unit,
) {
    if (content.body is ChapterBody.Images) {
        LocalComicReader(content, viewModel)
    } else {
        FixedBookReader(content, viewModel, onOpenToc, onMore)
    }
}

@Composable
private fun BodyChapterNavigation(content: ChapterContent, viewModel: ReaderViewModel) {
    val page = content.body.fixedPage()
    val media = content.body is ChapterBody.Media
    val previous = if (page != null) {
        "上一页"
    } else if (media) {
        "上一集"
    } else {
        "上一章 / 集"
    }
    val next = if (page != null) {
        "下一页"
    } else if (media) {
        "下一集"
    } else {
        "下一章 / 集"
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = viewModel::onRequestPreviousChapter, enabled = page == null || page.index > 0) {
            Text(previous)
        }
        if (page != null) Text("${page.index + 1} / ${page.count}", Modifier.align(Alignment.CenterVertically))
        TextButton(onClick = viewModel::onRequestNextChapter, enabled = page == null || page.index + 1 < page.count) {
            Text(next)
        }
    }
}

@Composable
private fun LocalPdfPage(body: ChapterBody.Pdf, viewModel: ReaderViewModel) {
    val page = body.localPage
    val jump by viewModel.bodyJump.collectAsStateWithLifecycle()
    val saved = remember(page, jump) {
        viewModel.bodyPosition(page.index)?.takeIf { it.revision == page.revision && it.pageId == page.id }?.viewport
    }
    io.shenread.core.pdf.PdfPageSurface(
        body.path,
        page,
        saved,
        { viewModel.recordPagePosition(page, it, jump) },
        Modifier.fillMaxSize(),
        resetKey = jump,
    )
}

@Composable
private fun LocalComicPage(body: ChapterBody.Images, viewModel: ReaderViewModel) {
    val page = requireNotNull(body.localPage)
    val saved = remember(page) {
        viewModel.bodyPosition(page.index)?.takeIf { it.revision == page.revision && it.pageId == page.id }?.viewport
    }
    LaunchedEffect(page) { viewModel.recordPagePosition(page, saved ?: PageViewport()) }
    io.shenread.core.ui.component.LocalPageSurface(
        body.urls.single(),
        "第 ${page.index + 1} 页",
        saved,
        { viewModel.recordPagePosition(page, it) },
        Modifier.fillMaxSize(),
        onReload = viewModel::onRetry,
    )
}

@Composable
private fun ImageChapter(body: ChapterBody.Images, content: ChapterContent, viewModel: ReaderViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    OnlineComicPageReader(body, content, viewModel, settings)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun MediaChapter(content: ChapterContent, body: ChapterBody.Media, viewModel: ReaderViewModel) {
    val context = LocalContext.current
    val book by viewModel.book.collectAsStateWithLifecycle()
    val playback by BookMediaService.playback.collectAsStateWithLifecycle()
    val player = playback.player?.takeIf { playback.bookId == content.chapter.bookId.value }
    LaunchedEffect(content.chapter.bookId, content.chapter.index, content.sourceKey) {
        if (playback.bookId != content.chapter.bookId.value || playback.chapter != content.chapter.index ||
            playback.sourceKey != content.sourceKey || playback.error != null
        ) {
            val restored = viewModel.bodyPosition(content.chapter.index)?.takeIf { it.sourceKey == content.sourceKey }
            BookMediaService.start(
                context,
                content.chapter.bookId.value,
                content.chapter.index,
                restored?.offset,
                restored?.sourceKey,
            )
        }
    }
    DisposableEffect(player) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onMediaItemTransition(item: androidx.media3.common.MediaItem?, reason: Int) {
                item?.mediaId?.toIntOrNull()?.let { viewModel.onJumpToChapter(it) }
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    PlaybackListeningLayout(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        summary = { compact ->
            PlaybackListeningSummary(
                title = content.chapter.title,
                coverWidth = if (compact) 104.dp else 152.dp,
                cover = { modifier ->
                    io.shenread.core.ui.component.BookCover(
                        name = book?.name.orEmpty(),
                        coverUrl = book?.effectiveCoverUrl,
                        bookId = content.chapter.bookId,
                        type = book?.type ?: io.shenread.core.model.book.BookType.AUDIO,
                        modifier = modifier,
                    )
                },
            )
        },
        controls = {
            playback.error?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = {
                    BookMediaService.start(context, content.chapter.bookId.value, content.chapter.index)
                }) { Text("重试") }
            }
            MediaControls(player)
            if (book?.isLocal != true) {
                TextButton(onClick = { viewModel.downloadAsset(body.url) }) { Text("下载本集") }
            }
            MediaLyrics(content, body)
        },
    )
}

@Composable
private fun OtherChapterBody(content: ChapterContent, viewModel: ReaderViewModel) {
    when (val body = content.body) {
        is ChapterBody.Images -> {
            if (body.localPage !=
                null
            ) {
                LocalComicPage(body, viewModel)
            } else {
                ImageChapter(body, content, viewModel)
            }
        }

        is ChapterBody.Media -> MediaChapter(content, body, viewModel)

        is ChapterBody.File -> Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("文件书源提供下载，可在下载管理中暂停、继续和打开文件。")
            Button(onClick = { viewModel.downloadAsset(body.url) }) { Text("下载文件") }
        }

        is ChapterBody.Text -> Unit

        is ChapterBody.Pdf -> Unit
    }
}
