@file:Suppress("MagicNumber")

package io.shenread.feature.reader.aloud

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.Slider
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.theme.ShenMotion
import io.shenread.core.designsystem.theme.ShenStyle
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.Bookmark
import io.shenread.feature.reader.RegisterSpeechPlayer

@Composable
fun ReadAloudHost(
    bookId: String,
    book: Book?,
    visible: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onBookmark: () -> Unit,
    onContents: () -> Unit,
    bookmarks: List<Bookmark>,
    onDeleteBookmark: (Long) -> Unit,
    onEditBookmarkNote: (Long, String?, (Boolean) -> Unit) -> Unit,
    readingPosition: io.shenread.core.model.book.ReadingLocator? = null,
    onJumpBookmark: (Bookmark) -> Unit = {},
) {
    val speech by ReadAloudStateHolder.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(speech.error, speech.bookId) {
        speech.error?.takeIf { speech.bookId == bookId || speech.bookId == null }?.let {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    BackHandler(visible, onBack = onDismiss)
    RegisterSpeechPlayer(bookId, visible, onOpen)
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible,
            enter = slideInVertically(tween(ShenMotion.PlayerEnterMs)) {
                it
            },
            exit = slideOutVertically(tween(ShenMotion.PlayerExitMs)) { it },
        ) {
            ReadAloudPlayer(
                bookId,
                book,
                onDismiss,
                onPlay,
                onBookmark,
                onContents,
                bookmarks,
                onDeleteBookmark,
                onEditBookmarkNote,
                readingPosition,
                {
                    onDismiss()
                    onJumpBookmark(it)
                },
            )
        }
    }
}

@Composable
private fun SpeechCover(book: Book?, modifier: Modifier) {
    io.shenread.core.ui.component.BookCover(
        book?.name ?: "听书",
        book?.effectiveCoverUrl,
        modifier,
        sourceUrl = book?.takeUnless { it.isLocal }?.origin,
        bookId = book?.id,
        type = book?.type ?: io.shenread.core.model.book.BookType.TEXT,
        origin = book?.origin,
    )
}

@Composable
private fun ReadAloudPlayer(
    bookId: String,
    book: Book?,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onBookmark: () -> Unit,
    onContents: () -> Unit,
    bookmarks: List<Bookmark>,
    onDeleteBookmark: (Long) -> Unit,
    onEditBookmarkNote: (Long, String?, (Boolean) -> Unit) -> Unit,
    readingPosition: io.shenread.core.model.book.ReadingLocator?,
    onJumpBookmark: (Bookmark) -> Unit,
    viewModel: ReadAloudViewModel = hiltViewModel(),
) {
    val speech by ReadAloudStateHolder.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val options by viewModel.options.collectAsStateWithLifecycle()
    val active = speech.activeFor(bookId)
    var drawer by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<SpeechDrawer?>(null) }
    LaunchedEffect(Unit) { viewModel.refresh() }
    Surface(
        Modifier.fillMaxSize().testTag("read-aloud-player").pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent() }
        },
    ) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                ShenIconButton(onClick = onDismiss, Modifier.testTag("read-aloud-collapse")) {
                    ShenIcon(ShenIcon.DOWN, "收起听书页")
                }
                Text(
                    book?.name ?: "听书",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.width(48.dp))
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                if (maxWidth >= 640.dp && maxWidth > maxHeight) {
                    Row(Modifier.fillMaxSize()) {
                        Column(
                            Modifier.weight(
                                .65f,
                            ).fillMaxHeight().verticalScroll(rememberScrollState()).padding(ShenStyle.SpaceXl.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(ShenStyle.SpaceLg.dp),
                        ) {
                            SpeechChapterSummary(book, speech, active)
                        }
                        SpeechPlayerContent(
                            book, speech, active, settings, options, viewModel, false,
                            { drawer = it }, onDismiss, onPlay, onContents, Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                } else {
                    SpeechPlayerContent(
                        book, speech, active, settings, options, viewModel, true,
                        { drawer = it }, onDismiss, onPlay, onContents, Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
    SpeechPlayerDrawer(
        drawer, speech, active, settings, options, bookmarks, onBookmark, onDeleteBookmark, onEditBookmarkNote,
        viewModel, { drawer = null }, if (active) speech.locator else readingPosition, onJumpBookmark,
    )
}

@Composable
private fun SpeechPlayerContent(
    book: Book?,
    speech: ReadAloudState,
    active: Boolean,
    settings: io.shenread.core.model.settings.ReadAloudSettings,
    options: ReadAloudOptions,
    viewModel: ReadAloudViewModel,
    showSummary: Boolean,
    open: (SpeechDrawer) -> Unit,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onContents: () -> Unit,
    modifier: Modifier,
) {
    Column(modifier) {
        Column(
            Modifier.weight(
                1f,
            ).fillMaxWidth().testTag("read-aloud-content").verticalScroll(rememberScrollState())
                .padding(horizontal = ShenStyle.SpaceLg.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ShenStyle.SpaceLg.dp),
        ) {
            if (showSummary) SpeechChapterSummary(book, speech, active)
            SpeechMenu(speech, active, settings.rate, open, onDismiss)
            ChapterSpeechProgress(
                speech,
                active,
                viewModel::seek,
                { viewModel.command(ReadAloudService.PREVIOUS_PARAGRAPH) },
                { viewModel.command(ReadAloudService.NEXT_PARAGRAPH) },
            )
            SpeechPlaybackButtons(speech, active, options, viewModel, onPlay, {
                onDismiss()
                onContents()
            })
            SpeechVoiceSettings(settings, options, open, viewModel::refresh)
            Spacer(Modifier.height(ShenStyle.SpaceXl.dp))
        }
    }
}

@Composable
private fun SpeechChapterSummary(book: Book?, speech: ReadAloudState, active: Boolean) {
    Spacer(Modifier.height(8.dp))
    io.shenread.feature.reader.PlaybackListeningSummary(
        title = if (active) speech.chapterTitle.ifBlank { "正在准备正文" } else book?.lastReadChapterTitle ?: "从当前阅读位置开始",
        cover = { SpeechCover(book, it.clip(RoundedCornerShape(12.dp))) },
        excerpt = if (active) speech.excerpt.ifBlank { "正在加载朗读内容" } else "点击播放，开始听书",
    )
}

@Composable
private fun SpeechPlaybackButtons(
    speech: ReadAloudState,
    active: Boolean,
    options: ReadAloudOptions,
    viewModel: ReadAloudViewModel,
    onPlay: () -> Unit,
    onContents: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        SpeechPlaybackStatus(speech, active, options)
        SpeechTransportControls(speech, active, options, viewModel, onPlay, onContents)
    }
}

@Composable
private fun SpeechPlaybackStatus(speech: ReadAloudState, active: Boolean, options: ReadAloudOptions) {
    val unavailable = !options.loading && (options.engines.isEmpty() || options.error != null)
    val status = when {
        unavailable -> options.error ?: "听书引擎不可用，请在听书设置中安装或选择语音引擎"

        !active -> "从当前阅读位置开始"

        else -> speech.error ?: speech.notice ?: when {
            speech.isLoading -> "正在准备朗读…"
            speech.isPlaying -> "正在朗读"
            else -> "已暂停"
        }
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
        Text(
            status,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = if (unavailable || speech.error != null) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            style = MaterialTheme.typography.bodySmall,
            modifier = if (unavailable) Modifier.testTag("read-aloud-unavailable") else Modifier,
        )
    }
}

@Composable
private fun SpeechTransportControls(
    speech: ReadAloudState,
    active: Boolean,
    options: ReadAloudOptions,
    viewModel: ReadAloudViewModel,
    onPlay: () -> Unit,
    onContents: () -> Unit,
) {
    Row(
        Modifier.widthIn(max = 520.dp).fillMaxWidth().testTag("read-aloud-transport"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = onContents,
            modifier = Modifier.width(48.dp).heightIn(min = 48.dp).testTag("read-aloud-contents"),
            contentPadding = PaddingValues(0.dp),
        ) {
            Text("目录", style = MaterialTheme.typography.labelMedium)
        }
        ShenIconButton(
            onClick = { viewModel.command(ReadAloudService.PREVIOUS_CHAPTER) },
            enabled =
                active && !speech.isLoading,
        ) {
            ShenIcon(ShenIcon.PREVIOUS, "上一章")
        }
        io.shenread.feature.reader.PlaybackToggle(
            playing = active && speech.isPlaying,
            onClick = onPlay,
            enabled =
                active || speech.isPreview ||
                    (!options.loading && options.error == null && options.engines.isNotEmpty()),
            modifier = Modifier.testTag("read-aloud-play"),
            large = true,
            description = if (active && speech.isPlaying) "暂停朗读" else "开始朗读",
        )
        ShenIconButton(
            onClick = { viewModel.command(ReadAloudService.NEXT_CHAPTER) },
            enabled =
                active && !speech.isLoading,
        ) {
            ShenIcon(ShenIcon.NEXT, "下一章")
        }
        TextButton(
            enabled = active || speech.isPreview,
            onClick = { viewModel.command(ReadAloudService.STOP) },
            modifier = Modifier.width(48.dp).heightIn(min = 48.dp).testTag("read-aloud-player-stop"),
            contentPadding = PaddingValues(0.dp),
        ) { Text("停止", style = MaterialTheme.typography.labelMedium) }
    }
}

@Composable
private fun ChapterSpeechProgress(
    speech: ReadAloudState,
    active: Boolean,
    onSeek: (Float) -> Unit,
    previous: () -> Unit,
    next: () -> Unit,
) {
    var seeking by remember { mutableStateOf(false) }
    var fraction by remember { mutableFloatStateOf(0f) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ShenIconButton(
                onClick = previous,
                enabled = active && !speech.isLoading,
                modifier = Modifier.testTag("read-aloud-previous-paragraph"),
            ) {
                ShenIcon(ShenIcon.REWIND, "上一段")
            }
            Slider(
                value = if (seeking) {
                    fraction
                } else if (active) {
                    speech.chapterProgress
                } else {
                    0f
                },
                onValueChange = {
                    seeking = true
                    fraction = it
                },
                onValueChangeFinished = {
                    onSeek(fraction)
                    seeking = false
                },
                enabled = active && !speech.isLoading && speech.locator != null,
                modifier = Modifier.weight(1f).testTag("read-aloud-progress"),
            )
            ShenIconButton(
                onClick = next,
                enabled = active && !speech.isLoading,
                modifier = Modifier.testTag("read-aloud-next-paragraph"),
            ) {
                ShenIcon(ShenIcon.FAST_FORWARD, "下一段")
            }
        }
        Text(
            "本章 ${(
                (
                    if (seeking) {
                        fraction
                    } else if (active) {
                        speech.chapterProgress
                    } else {
                        0f
                    }
                    ) * 100
                ).toInt()}%",
            Modifier.align(Alignment.CenterHorizontally),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
