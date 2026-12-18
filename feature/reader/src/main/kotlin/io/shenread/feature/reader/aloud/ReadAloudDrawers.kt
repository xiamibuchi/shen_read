@file:Suppress("MagicNumber")
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.shenread.feature.reader.aloud

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.OutlinedButton
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.Slider
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.Bookmark
import io.shenread.core.model.settings.ReadAloudSettings
import io.shenread.core.ui.component.NumberSlider
import io.shenread.feature.reader.excerpt
import io.shenread.feature.reader.matchesPosition
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun SpeechPlayerDrawer(
    drawer: SpeechDrawer?,
    speech: ReadAloudState,
    active: Boolean,
    settings: ReadAloudSettings,
    options: ReadAloudOptions,
    bookmarks: List<Bookmark>,
    addBookmark: () -> Unit,
    removeBookmark: (Long) -> Unit,
    editNote: (Long, String?, (Boolean) -> Unit) -> Unit,
    viewModel: ReadAloudViewModel,
    dismiss: () -> Unit,
    bookmarkPosition: io.shenread.core.model.book.ReadingLocator?,
    onJumpBookmark: (Bookmark) -> Unit,
) {
    when (drawer) {
        SpeechDrawer.TIMER -> SpeechTimerDrawer(speech, active, {
            viewModel.command(ReadAloudService.TIMER, it)
        }, dismiss)

        SpeechDrawer.RATE -> SpeechRateDrawer(settings.rate, viewModel::setRate, dismiss)

        SpeechDrawer.BOOKMARKS -> SpeechBookmarksDrawer(
            bookmarks,
            bookmarkPosition,
            bookmarkPosition != null && (!active || !speech.isLoading),
            addBookmark,
            removeBookmark,
            editNote,
            {
                if (active) viewModel.jump(it) else onJumpBookmark(it)
                dismiss()
            },
            dismiss,
        )

        SpeechDrawer.ENGINE, SpeechDrawer.VOICE -> SpeechVoiceDrawer(
            drawer == SpeechDrawer.ENGINE,
            settings,
            options,
            speech.isPreview,
            viewModel,
            dismiss,
        )

        null -> Unit
    }
}

@Composable
internal fun SpeechTimerDrawer(speech: ReadAloudState, active: Boolean, setTimer: (Int) -> Unit, dismiss: () -> Unit) {
    val remaining = ((speech.sleepRemainingSeconds + 59) / 60).toInt().coerceIn(0, MAX_TIMER_MINUTES)
    var hours by remember { mutableIntStateOf(remaining / 60) }
    var minutes by remember { mutableIntStateOf(remaining % 60) }
    EdgeToEdgeSheet(onDismissRequest = dismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(
                rememberScrollState(),
            ).padding(24.dp).testTag("read-aloud-timer-drawer"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("定时关闭", style = MaterialTheme.typography.titleLarge)
            Text("$hours 小时 $minutes 分钟后停止播放", style = MaterialTheme.typography.bodyMedium)
            Text("分钟：$minutes")
            Slider(
                minutes.toFloat(),
                { minutes = it.roundToInt() },
                valueRange = 0f..59f,
                steps = 58,
                enabled = active && hours < 24,
                modifier = Modifier.testTag("read-aloud-timer-minutes"),
            )
            Text("小时：$hours")
            Slider(
                hours.toFloat(),
                {
                    hours = it.roundToInt()
                    if (hours ==
                        24
                    ) {
                        minutes = 0
                    }
                },
                valueRange = 0f..24f,
                steps = 23,
                enabled = active,
                modifier = Modifier.testTag("read-aloud-timer-hours"),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = {
                    setTimer(0)
                    dismiss()
                }, enabled = active, modifier = Modifier.weight(1f)) { Text("关闭定时") }
                Button(
                    onClick = {
                        setTimer(hours * 60 + minutes)
                        dismiss()
                    },
                    enabled =
                        active && hours * 60 + minutes > 0,
                    modifier = Modifier.weight(1f).testTag("read-aloud-timer-apply"),
                ) { Text("开始定时") }
            }
            OutlinedButton(
                onClick = {
                    setTimer(-1)
                    dismiss()
                },
                enabled = active,
                modifier = Modifier.fillMaxWidth().testTag("read-aloud-timer-chapter"),
            ) {
                Text(if (speech.stopAtChapterEnd) "已设置：听完本章停止播放" else "听完本章停止播放")
            }
        }
    }
}

@Composable
internal fun SpeechRateDrawer(rate: Float, setRate: (Float) -> Unit, dismiss: () -> Unit) {
    var value by remember(rate) { mutableFloatStateOf(rate) }
    EdgeToEdgeSheet(onDismissRequest = dismiss) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp).testTag("read-aloud-rate-drawer"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("语速设置", style = MaterialTheme.typography.titleLarge)
            NumberSlider(
                value = value,
                onValueChange = { value = it },
                range = ReadAloudSettings.MIN_RATE..ReadAloudSettings.MAX_RATE,
                step = 0.1f,
                valueLabel = { "${String.format(Locale.ROOT, "%.1f", it)} 倍" },
                lowerLabel = "慢",
                upperLabel = "快",
                onValueChangeFinished = { setRate(value) },
                tag = "read-aloud-rate-slider",
            )
            Button(onClick = dismiss, modifier = Modifier.align(Alignment.End).testTag("read-aloud-drawer-done")) {
                Text("完成")
            }
        }
    }
}

@Composable
private fun SpeechBookmarksDrawer(
    bookmarks: List<Bookmark>,
    position: io.shenread.core.model.book.ReadingLocator?,
    canAdd: Boolean,
    add: () -> Unit,
    remove: (Long) -> Unit,
    editNote: (Long, String?, (Boolean) -> Unit) -> Unit,
    jump: (Bookmark) -> Unit,
    dismiss: () -> Unit,
) {
    val current = bookmarks.firstOrNull { it.matchesPosition(position) }
    var editing by remember { mutableStateOf<Long?>(null) }
    EdgeToEdgeSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().testTag("read-aloud-bookmarks-drawer")) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("书签", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(
                    onClick = { if (current == null) add() else remove(current.id) },
                    enabled = canAdd,
                    modifier = Modifier.testTag("read-aloud-bookmark-toggle"),
                ) {
                    Text(if (current == null) "添加当前位置" else "取消当前位置书签")
                }
            }
            if (bookmarks.isEmpty()) Text("还没有书签，可以标记当前阅读位置", Modifier.padding(24.dp))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(bookmarks, key = { it.id }) { bookmark ->
                    Box(Modifier.testTag("read-aloud-bookmark-${bookmark.id}")) {
                        io.shenread.feature.reader.NavigationBookmarkRow(
                            bookmark,
                            { jump(bookmark) },
                            { remove(bookmark.id) },
                            { editing = bookmark.id },
                        )
                    }
                }
            }
        }
    }
    bookmarks.firstOrNull { it.id == editing }?.let { bookmark ->
        io.shenread.feature.reader.BookmarkNoteEditor(bookmark, { note, done -> editNote(bookmark.id, note, done) }) {
            editing =
                null
        }
    }
}

@Composable
private fun SpeechVoiceDrawer(
    engine: Boolean,
    settings: ReadAloudSettings,
    options: ReadAloudOptions,
    previewing: Boolean,
    viewModel: ReadAloudViewModel,
    dismiss: () -> Unit,
) {
    val entries = if (engine) {
        listOf("" to "跟随系统") + options.engines.map { it.id to it.label }
    } else {
        listOf("" to "默认中文音色") + options.voices.map { it.id to it.label }
    }
    val selected = if (engine) settings.engine else settings.voice
    EdgeToEdgeSheet(onDismissRequest = dismiss) {
        Text(if (engine) "语音引擎" else "选择音色", Modifier.padding(24.dp), style = MaterialTheme.typography.titleLarge)
        io.shenread.core.designsystem.component.StableLinearProgress(options.loading)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            items(entries.distinctBy { it.first }, key = { it.first }) { (id, label) ->
                ListItem(
                    headlineContent = {
                        Text(label)
                    },
                    leadingContent = { RadioButton(selected == id, onClick = null) },
                    modifier = Modifier.clickable(enabled = !options.loading, role = Role.RadioButton) {
                        if (engine) viewModel.chooseEngine(id) else viewModel.chooseVoice(id)
                        dismiss()
                    },
                )
            }
        }
        if (!engine) {
            TextButton(
                onClick = viewModel::preview,
                enabled = options.engines.isNotEmpty(),
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                Text(if (previewing) "停止试听" else "试听声音")
            }
            Text("标注“需联网”的音色由所选语音引擎联网处理正文。", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
        }
        TextButton(
            onClick = dismiss,
            modifier = Modifier.align(Alignment.End).padding(horizontal = 16.dp)
                .testTag("read-aloud-drawer-done"),
        ) { Text("完成") }
    }
}

private const val MAX_TIMER_MINUTES = 24 * 60
