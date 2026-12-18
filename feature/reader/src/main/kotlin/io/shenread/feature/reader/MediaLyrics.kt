package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.ChapterContent
import io.shenread.core.model.book.LrcLyrics
import io.shenread.core.ui.component.ShenLazyColumn
import io.shenread.feature.reader.media.MediaLyricsRequest
import io.shenread.feature.reader.media.MediaLyricsViewModel
import io.shenread.feature.reader.media.PlaybackViewModel

private const val OFFSET_STEP_MS = 500L

@Composable
internal fun MediaLyrics(
    content: ChapterContent,
    body: ChapterBody.Media,
    lyricsViewModel: MediaLyricsViewModel = hiltViewModel(),
    playbackViewModel: PlaybackViewModel = hiltViewModel(),
) {
    val request = remember(content.sourceKey, content.chapter, body.url, body.lyric, body.headers) {
        body.lyric?.takeIf { it.isNotBlank() }?.let {
            MediaLyricsRequest(
                content.sourceKey.orEmpty(),
                content.chapter.url ?: body.url,
                it,
                body.headers,
            )
        }
    }
    LaunchedEffect(request) { lyricsViewModel.load(request) }
    val state by lyricsViewModel.state.collectAsStateWithLifecycle()
    val playback by playbackViewModel.media.collectAsStateWithLifecycle()
    if (request == null || state.key != request.key) return
    val lyrics = state.lyrics
    when {
        state.loading -> Text("正在加载歌词…")

        state.error != null -> {
            Text(requireNotNull(state.error))
            TextButton(onClick = { lyricsViewModel.load(request) }) { Text("重试歌词") }
        }

        lyrics != null -> {
            val matches = playback.contentId == content.chapter.bookId.value &&
                playback.chapter == content.chapter.index && playback.sourceKey == content.sourceKey
            LrcLyricsPanel(
                lyrics,
                if (matches) playback.positionMs else 0,
                state.delayMs,
                lyricsViewModel::setDelay,
                synchronized = matches,
            )
            state.offsetError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
internal fun LrcLyricsPanel(
    lyrics: LrcLyrics,
    positionMs: Long,
    delayMs: Long,
    onDelay: (Long) -> Unit,
    synchronized: Boolean = true,
) {
    val active = if (synchronized) lyrics.currentLine(positionMs, delayMs) else -1
    val scroll = rememberLazyListState()
    val scrollOffset = with(LocalDensity.current) { -48.dp.roundToPx() }
    LaunchedEffect(lyrics, active) {
        if (lyrics.lines.isNotEmpty()) scroll.animateScrollToItem(active.coerceAtLeast(0), scrollOffset)
    }
    Column(Modifier.fillMaxWidth().testTag("lrc-panel")) {
        Text("歌词", style = MaterialTheme.typography.titleSmall)
        ShenLazyColumn(
            Modifier.fillMaxWidth().height(180.dp),
            state = scroll,
            contentPadding = PaddingValues(vertical = 12.dp),
        ) {
            itemsIndexed(lyrics.lines) { index, line ->
                Text(
                    line.text.ifBlank { "♪" },
                    Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("lrc-line-$index")
                        .semantics { selected = index == active },
                    color = if (index == active) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    fontWeight = if (index == active) FontWeight.Bold else FontWeight.Normal,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        Text(
            when {
                delayMs > 0 -> "歌词延后 ${delayMs / 1000.0} 秒"
                delayMs < 0 -> "歌词提前 ${-delayMs / 1000.0} 秒"
                else -> "歌词时间偏移：0 秒"
            },
            style = MaterialTheme.typography.bodySmall,
        )
        FlowRow {
            TextButton(onClick = { onDelay(delayMs - OFFSET_STEP_MS) }, enabled = delayMs > -LrcLyrics.MAX_DELAY_MS) {
                Text("提前 0.5 秒")
            }
            TextButton(onClick = { onDelay(delayMs + OFFSET_STEP_MS) }, enabled = delayMs < LrcLyrics.MAX_DELAY_MS) {
                Text("延后 0.5 秒")
            }
            TextButton(onClick = { onDelay(0) }, enabled = delayMs != 0L) { Text("重置偏移") }
        }
    }
}
