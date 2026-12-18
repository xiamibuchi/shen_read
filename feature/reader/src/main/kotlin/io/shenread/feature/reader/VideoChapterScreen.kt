package io.shenread.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.Slider
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.ChapterContent
import io.shenread.feature.reader.danmaku.DanmakuItem
import io.shenread.feature.reader.danmaku.DanmakuView
import io.shenread.feature.reader.media.BookMediaService
import kotlin.math.roundToInt

@Composable
internal fun VideoChapterScreen(
    content: ChapterContent,
    viewModel: ReaderViewModel,
    onOpenToc: () -> Unit,
    onMore: () -> Unit,
) {
    val chrome = LocalReaderChrome.current
    val fullScreen = LocalReaderOrientation.current?.landscape == true
    val book by viewModel.book.collectAsStateWithLifecycle()
    val chapters by viewModel.chapters.collectAsStateWithLifecycle()
    val playback by BookMediaService.playback.collectAsStateWithLifecycle()
    val player = playback.player?.takeIf { playback.bookId == content.chapter.bookId.value }
    val state = rememberVideoScreenState(player, content, viewModel)
    val danmaku = rememberVideoDanmaku(content)
    SideEffect { state.hasDanmaku = danmaku.isNotEmpty() }
    LaunchedEffect(content.chapter.bookId, content.chapter.index, content.sourceKey) {
        if (playback.bookId != content.chapter.bookId.value || playback.chapter != content.chapter.index ||
            playback.sourceKey != content.sourceKey || playback.error != null
        ) {
            val restored = viewModel.bodyPosition(content.chapter.index)?.takeIf { it.sourceKey == content.sourceKey }
            BookMediaService.start(
                state.context,
                content.chapter.bookId.value,
                content.chapter.index,
                restored?.offset,
                restored?.sourceKey,
            )
        }
    }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).testTag("video-reader")) {
        VideoPlayerSurface(
            player,
            state,
            danmaku,
            Modifier.fillMaxWidth().then(
                if (fullScreen) {
                    Modifier.weight(
                        1f,
                    )
                } else {
                    Modifier.aspectRatio(minOf(DEFAULT_VIDEO_ASPECT, state.aspect))
                },
            ),
            onBack = {
                viewModel.flushPosition()
                chrome.requestBack()
            },
            onMore = onMore,
        )
        if (!fullScreen) {
            VideoChapterDetails(book?.name ?: "视频", chapters, content.chapter.index, state, onOpenToc) { index ->
                if (!state.episodeSwitching && index != content.chapter.index) {
                    state.episodeSwitching = true
                    viewModel.onJumpToChapter(index)
                }
            }
            MediaOptions(player)
            playback.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun VideoPlayerSurface(
    player: Player?,
    state: VideoScreenState,
    danmaku: List<DanmakuItem>,
    modifier: Modifier,
    onBack: () -> Unit,
    onMore: () -> Unit,
) {
    Box(modifier.background(MaterialTheme.colorScheme.scrim)) {
        AndroidView(
            factory = { context ->
                android.view.LayoutInflater.from(context).inflate(R.layout.view_video_player, null, false)
                    .also { (it as androidx.media3.ui.PlayerView).player = player }
            },
            update = { (it as androidx.media3.ui.PlayerView).player = player },
            onRelease = { (it as androidx.media3.ui.PlayerView).player = null },
            modifier = Modifier.fillMaxSize(),
        )
        if (state.danmakuVisible && danmaku.isNotEmpty()) {
            AndroidView(
                factory = { DanmakuView(it) },
                update = {
                    it.setItems(danmaku)
                    it.setOpacity(state.danmakuOpacity)
                    it.setPlayback(state.position, state.playing, state.speed)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        VideoDragGestureLayer(
            modifier = Modifier.fillMaxSize(),
            player = player,
            duration = state.duration,
            onSeekPreview = { state.seekPreview = it },
            onBrightness = state::adjustBrightness,
            onVolume = state::adjustVolume,
        )
        VideoTapGestureLayer(
            Modifier.fillMaxSize(),
            onTap = { state.controlsVisible = !state.controlsVisible },
            onDoubleTap = { state.togglePlayback(player) },
            onLongPress = { state.boostPlayback(player, it) },
        )
        state.seekPreview?.let {
            VideoGestureFeedback(
                "${playbackTime(it)} / ${playbackTime(state.duration)}",
                Modifier.align(Alignment.Center),
            )
        }
        state.gestureFeedback?.let { VideoGestureFeedback(it, Modifier.align(Alignment.Center)) }
        if (state.controlsVisible) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.inverseOnSurface) {
                VideoTopControls(onBack, onMore, Modifier.align(Alignment.TopCenter))
                VideoPlaybackControls(player, state, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

@Composable
private fun VideoGestureFeedback(text: String, modifier: Modifier) {
    Surface(
        modifier,
        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = VIDEO_FEEDBACK_ALPHA),
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shape = MaterialTheme.shapes.medium,
    ) {
        Text(text, Modifier.padding(horizontal = 18.dp, vertical = 12.dp), style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun VideoTopControls(onBack: () -> Unit, onMore: () -> Unit, modifier: Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        ShenIconButton(onClick = onBack) { ShenIcon(ShenIcon.BACK, "返回", Modifier.size(22.dp)) }
        Spacer(Modifier.weight(1f))
        ShenIconButton(onClick = onMore) { ShenIcon(ShenIcon.MORE, "更多", Modifier.size(22.dp)) }
    }
}

@Composable
private fun VideoPlaybackControls(player: Player?, state: VideoScreenState, modifier: Modifier) {
    val orientation = LocalReaderOrientation.current
    Row(
        modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlaybackToggle(state.playing, { state.togglePlayback(player) })
        PlaybackProgress(
            modifier = Modifier.weight(1f),
            fraction = if (state.duration > 0) state.position.toFloat() / state.duration else 0f,
            onSeek = { player?.seekTo((it * state.duration).toLong()) },
            enabled = player?.isCurrentMediaItemSeekable == true && state.duration > 0,
        )
        Text(
            "${playbackTime(state.position)}/${playbackTime(state.duration)}",
            color = LocalContentColor.current,
            style = MaterialTheme.typography.labelSmall,
        )
        ShenIconButton(onClick = { state.danmakuVisible = !state.danmakuVisible }) {
            ShenIcon(ShenIcon.TOC, if (state.danmakuVisible) "隐藏弹幕" else "显示弹幕", Modifier.size(21.dp))
        }
        if (orientation != null) VideoOrientationControl()
    }
}

@Composable
private fun VideoOrientationControl() {
    val action = LocalReaderOrientation.current ?: return
    ShenIconButton(onClick = action.toggle) {
        ShenIcon(
            if (action.landscape) ShenIcon.PORTRAIT else ShenIcon.LANDSCAPE,
            if (action.landscape) "退出全屏" else "全屏",
            Modifier.size(21.dp),
        )
    }
}

@Composable
private fun VideoChapterDetails(
    title: String,
    chapters: List<BookChapter>,
    currentIndex: Int,
    state: VideoScreenState,
    onMore: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (chapters.count { !it.isVolume } > 1) {
            Text(
                "选集",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
            )
            VideoEpisodeGrid(chapters, currentIndex, onSelect, onMore)
        }
        if (state.hasDanmaku) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "弹幕透明度 ${(state.danmakuOpacity * PERCENT).roundToInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                )
                Slider(
                    value = state.danmakuOpacity,
                    onValueChange = { state.danmakuOpacity = it },
                    modifier = Modifier.weight(1f),
                    valueRange = MIN_DANMAKU_OPACITY..1f,
                )
            }
        }
    }
}

@Composable
internal fun VideoEpisodeGrid(
    chapters: List<BookChapter>,
    currentIndex: Int,
    onSelect: (Int) -> Unit,
    onMore: () -> Unit,
) {
    if (chapters.isEmpty()) {
        Text("暂无选集", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth / 80.dp).toInt().coerceIn(MIN_EPISODE_COLUMNS, MAX_EPISODE_COLUMNS)
        val hasMore = chapters.size > columns * EPISODE_ROWS
        val count = if (hasMore) columns * EPISODE_ROWS - 1 else chapters.size.coerceAtMost(columns * EPISODE_ROWS)
        val cells = chapters.take(count) + if (hasMore) listOf(null) else emptyList()
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier.fillMaxWidth().height(104.dp),
            userScrollEnabled = false,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(cells, key = { it?.index ?: -1 }) { chapter ->
                VideoEpisodeCell(chapter, currentIndex) { if (chapter == null) onMore() else onSelect(chapter.index) }
            }
        }
    }
}

@Composable
private fun VideoEpisodeCell(chapter: BookChapter?, currentIndex: Int, onClick: () -> Unit) {
    val current = chapter?.index == currentIndex
    Surface(
        modifier = Modifier.fillMaxWidth().height(
            49.dp,
        ).then(if (current) Modifier else Modifier.clickable(onClick = onClick)),
        shape = RoundedCornerShape(10.dp),
        color = when {
            chapter == null -> MaterialTheme.colorScheme.secondaryContainer
            current -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.surfaceVariant
        },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                chapter?.title ?: "更多集数",
                modifier = Modifier.padding(horizontal = 4.dp),
                maxLines = 2,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

internal const val DEFAULT_VIDEO_ASPECT = 16f / 9f
private const val VIDEO_FEEDBACK_ALPHA = .98f
private const val MIN_DANMAKU_OPACITY = .1f
private const val PERCENT = 100
private const val EPISODE_ROWS = 2
private const val MIN_EPISODE_COLUMNS = 3
private const val MAX_EPISODE_COLUMNS = 8
