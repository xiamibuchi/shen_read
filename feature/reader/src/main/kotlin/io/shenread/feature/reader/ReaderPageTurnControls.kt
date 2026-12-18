package io.shenread.feature.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.Window
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.shenread.core.designsystem.component.ShenSheet
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.ui.component.ReaderAutoTurnIntervalSelector
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val MILLIS_PER_SECOND = 1000L
private const val MILLIS_PER_MINUTE = 60_000L
private const val AUTO_TURN_RETRY_DELAY_MS = 2000L
private const val TIMER_TICK_MS = 5_000L

/** Provided by each reading screen; null outside a reader so setup sheets hide these controls. */
internal val LocalReaderPageTurn = staticCompositionLocalOf<ReaderPageTurnControls?> { null }

/**
 * Page turns requested without a gesture: auto turn and volume keys.
 *
 * A reading surface binds its own handlers while composed, so the reader never guesses which
 * format is on screen and every format keeps its existing navigation rules (chapter end,
 * comic spread, continuous scroll, manga direction).
 */
@Stable
internal class ReaderPageTurnControls(
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val onStart: (() -> Unit) -> Unit = {},
    private val onStop: (() -> Unit) -> Unit = {},
) {
    var autoTurn by mutableStateOf(false)
        private set

    /** Explicit pause keeps the mode armed without turning pages; chrome and panels pause separately. */
    var pausedByUser by mutableStateOf(false)
        private set

    /** Reading chrome asks the overlay to open its settings sheet, e.g. while auto turn runs. */
    var settingsRequest by mutableIntStateOf(0)
        private set

    /** Continuous text owns a frame-paced scroll driver instead of interval page turns. */
    var smoothAutoScroll by mutableStateOf(false)
        private set

    /** Chrome, panels and read-aloud pauses reported by the reader overlay. */
    var externallyPaused by mutableStateOf(false)
        internal set

    /** Chosen sleep-timer duration; zero means off. */
    var stopAfterMinutes by mutableIntStateOf(0)
        private set

    /** Minutes left on the sleep timer; maintained while auto turn is armed. */
    var timerRemainingMinutes by mutableIntStateOf(0)
        private set

    private var stopAtMillis: Long? = null
    var notifier: (suspend (String) -> Unit)? = null
        internal set

    private var handlers by mutableStateOf<Handlers?>(null)
    private val stop = ::stopAutoTurn

    val supported: Boolean get() = handlers != null

    fun startAutoTurn() {
        if (!autoTurn) onStart(stop)
        autoTurn = true
        pausedByUser = false
    }

    fun stopAutoTurn() {
        if (autoTurn) onStop(stop)
        autoTurn = false
        pausedByUser = false
        clearStopTimer()
    }

    fun setStopTimer(minutes: Int) {
        if (minutes <= 0) {
            clearStopTimer()
            return
        }
        stopAfterMinutes = minutes
        stopAtMillis = now() + minutes * MILLIS_PER_MINUTE
        timerRemainingMinutes = minutes
    }

    fun clearStopTimer() {
        stopAfterMinutes = 0
        stopAtMillis = null
        timerRemainingMinutes = 0
    }

    fun stopTimerRemainingMillis(): Long? = stopAtMillis?.minus(now())

    internal fun updateTimerRemaining(minutes: Int) {
        timerRemainingMinutes = minutes
    }

    internal fun useSmoothAutoScroll(enabled: Boolean) {
        smoothAutoScroll = enabled
    }

    fun toggleAutoTurnPause() {
        if (autoTurn) pausedByUser = !pausedByUser
    }

    fun openSettings() {
        settingsRequest++
    }

    fun turn(forward: Boolean): Boolean = handlers?.let { if (forward) it.next() else it.previous() } == true

    val canForward: Boolean get() = handlers?.let { it.canNext() } == true

    fun paused(): Boolean = handlers?.paused() == true

    internal fun bind(value: Handlers) {
        handlers = value
    }

    internal fun unbind(value: Handlers) {
        if (handlers === value) handlers = null
    }

    internal class Handlers(
        val next: () -> Boolean,
        val previous: () -> Boolean,
        val canNext: () -> Boolean,
        val paused: () -> Boolean,
    )
}

/** Binds the visible reading surface; the latest lambdas stay valid across recompositions. */
@Composable
internal fun ReaderPageTurnSource(
    next: () -> Boolean,
    previous: () -> Boolean,
    canNext: () -> Boolean,
    paused: () -> Boolean = { false },
) {
    val controls = LocalReaderPageTurn.current ?: return
    val latestNext by rememberUpdatedState(next)
    val latestPrevious by rememberUpdatedState(previous)
    val latestCanNext by rememberUpdatedState(canNext)
    val latestPaused by rememberUpdatedState(paused)
    DisposableEffect(controls) {
        val handlers = ReaderPageTurnControls.Handlers(
            next = { latestNext() },
            previous = { latestPrevious() },
            canNext = { latestCanNext() },
            paused = { latestPaused() },
        )
        controls.bind(handlers)
        onDispose { controls.unbind(handlers) }
    }
}

/**
 * Turns one screen per interval while enabled.
 *
 * Sheets, selections, backgrounding and read-aloud pause the countdown; reaching the last
 * screen of the book stops it so it never flips back and forth silently.
 */
@Composable
internal fun ReaderAutoTurnEffect(
    controls: ReaderPageTurnControls?,
    intervalSeconds: Int,
    paused: Boolean,
    notify: suspend (String) -> Unit,
) {
    if (controls == null) return
    val resumed by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val running = resumed.isAtLeast(Lifecycle.State.RESUMED)
    val latestNotify by rememberUpdatedState(notify)
    LaunchedEffect(controls, controls.autoTurn, intervalSeconds, paused, running) {
        if (!controls.autoTurn || paused || !running) return@LaunchedEffect
        while (isActive) {
            delay(intervalSeconds.coerceAtLeast(1) * MILLIS_PER_SECOND)
            if (controls.smoothAutoScroll) continue
            when (autoTurnStep(controls)) {
                AutoTurnStep.INACTIVE -> return@LaunchedEffect

                AutoTurnStep.FINISHED -> {
                    controls.stopAutoTurn()
                    latestNotify("已到最后一页，自动翻页已停止")
                    return@LaunchedEffect
                }

                AutoTurnStep.STUCK -> {
                    controls.stopAutoTurn()
                    latestNotify("页码暂时没能前进，自动翻页已停止")
                    return@LaunchedEffect
                }

                AutoTurnStep.WAITING -> Unit
            }
        }
    }
    DisposableEffect(controls) { onDispose { controls.stopAutoTurn() } }
}

internal enum class AutoTurnStep { WAITING, INACTIVE, FINISHED, STUCK }

internal suspend fun autoTurnStep(controls: ReaderPageTurnControls): AutoTurnStep = when {
    !controls.autoTurn -> AutoTurnStep.INACTIVE
    controls.pausedByUser || controls.paused() || !controls.supported -> AutoTurnStep.WAITING
    !controls.canForward -> AutoTurnStep.FINISHED
    controls.turn(true) -> AutoTurnStep.WAITING
    retryForward(controls) -> AutoTurnStep.WAITING
    else -> AutoTurnStep.STUCK
}

private suspend fun retryForward(controls: ReaderPageTurnControls): Boolean {
    delay(AUTO_TURN_RETRY_DELAY_MS)
    return controls.turn(true)
}

/**
 * Consumes volume keys while reading instead of changing the system volume.
 * Volume down advances, volume up returns; dialogs own their window and keep normal volume.
 */
@Composable
internal fun ReaderVolumeKeyPageTurn(controls: ReaderPageTurnControls?, enabled: Boolean, blocked: Boolean) {
    if (controls == null) return
    val view = LocalView.current
    val window = remember(view) { view.readerWindow() } ?: return
    val latestEnabled by rememberUpdatedState(enabled)
    val latestBlocked by rememberUpdatedState(blocked)
    DisposableEffect(window, controls) {
        val original = window.callback
        var consumedPress = false
        val observer = object : Window.Callback by original {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN && event.keyCode != KeyEvent.KEYCODE_VOLUME_UP) {
                    return original.dispatchKeyEvent(event)
                }
                if (event.action == KeyEvent.ACTION_UP && consumedPress) {
                    consumedPress = false
                    return true
                }
                if (!latestEnabled || latestBlocked || !controls.supported) return original.dispatchKeyEvent(event)
                val forward = event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                return when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (event.repeatCount == 0) controls.turn(forward)
                        consumedPress = true
                        true
                    }

                    KeyEvent.ACTION_UP -> {
                        consumedPress = false
                        true
                    }

                    else -> original.dispatchKeyEvent(event)
                }
            }
        }
        window.callback = observer
        onDispose { if (window.callback === observer) window.callback = original }
    }
}

private fun View.readerWindow(): Window? {
    val dialog = generateSequence(parent) { it.parent }.filterIsInstance<DialogWindowProvider>().firstOrNull()
    return dialog?.window ?: context.readerActivity()?.window
}

private tailrec fun Context.readerActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.readerActivity()
    else -> null
}

/**
 * Runs the automatic page turn timer and hosts its settings sheet.
 *
 * Reading chrome and settings pause the countdown. The floating panel shares these settings.
 */
@Composable
internal fun ReaderAutoTurnLayer(
    controls: ReaderPageTurnControls?,
    settings: ReaderSettings,
    paused: Boolean,
    onIntervalChange: (Int) -> Unit,
    notify: suspend (String) -> Unit,
) {
    if (controls == null) return
    val chrome = LocalReaderChrome.current
    var showSettings by remember { mutableStateOf(false) }
    val pausedNow = paused || chrome.visible || showSettings
    SideEffect {
        controls.externallyPaused = pausedNow
        controls.notifier = notify
    }
    ReaderAutoTurnEffect(
        controls,
        settings.autoTurnIntervalSeconds,
        paused = pausedNow || controls.pausedByUser,
        notify = notify,
    )
    val latestNotify by rememberUpdatedState(notify)
    LaunchedEffect(controls, controls.autoTurn, controls.stopAfterMinutes) {
        if (!controls.autoTurn || controls.stopAfterMinutes <= 0) return@LaunchedEffect
        while (isActive) {
            val remaining = controls.stopTimerRemainingMillis() ?: return@LaunchedEffect
            controls.updateTimerRemaining(
                ((remaining + MILLIS_PER_MINUTE - 1) / MILLIS_PER_MINUTE).toInt().coerceAtLeast(0),
            )
            if (remaining <= 0) {
                controls.stopAutoTurn()
                latestNotify("定时时间已到，自动翻页已停止")
                return@LaunchedEffect
            }
            delay(remaining.coerceAtMost(TIMER_TICK_MS))
        }
    }
    LaunchedEffect(controls.autoTurn) {
        if (!controls.autoTurn) showSettings = false
    }
    var seenRequest by remember(controls) { mutableIntStateOf(controls.settingsRequest) }
    LaunchedEffect(controls.settingsRequest) {
        if (controls.settingsRequest != seenRequest) {
            seenRequest = controls.settingsRequest
            showSettings = true
        }
    }
    RegisterAutoTurnControls(controls, settings.autoTurnIntervalSeconds, onIntervalChange)
    if (showSettings) {
        AutoTurnSettingsSheet(
            intervalSeconds = settings.autoTurnIntervalSeconds,
            paused = controls.pausedByUser,
            stopAfterMinutes = controls.stopAfterMinutes,
            remainingMinutes = controls.timerRemainingMinutes,
            onInterval = onIntervalChange,
            onStopTimer = controls::setStopTimer,
            onClose = {
                controls.stopAutoTurn()
                showSettings = false
            },
            onDismiss = { showSettings = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutoTurnSettingsSheet(
    intervalSeconds: Int,
    paused: Boolean,
    stopAfterMinutes: Int,
    remainingMinutes: Int,
    onInterval: (Int) -> Unit,
    onStopTimer: (Int) -> Unit,
    onClose: () -> Unit,
    onDismiss: () -> Unit,
) {
    ShenSheet(
        onDismissRequest = onDismiss,
        title = if (paused) "自动翻页 · 已暂停" else "自动翻页",
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ReaderAutoTurnIntervalSelector(intervalSeconds, onInterval)
            Text(
                "定时停止",
                Modifier.padding(start = 4.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AUTO_TURN_TIMER_OPTIONS.forEach { minutes ->
                    FilterChip(
                        selected = stopAfterMinutes == minutes,
                        onClick = { onStopTimer(minutes) },
                        label = { Text(autoTurnTimerLabel(minutes)) },
                    )
                }
            }
            if (remainingMinutes > 0) {
                Text(
                    "剩余 " + autoTurnRemainingLabel(remainingMinutes),
                    Modifier.padding(start = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = onClose,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(bottom = 8.dp),
                contentColor = MaterialTheme.colorScheme.primary,
            ) {
                Text("关闭自动翻页")
            }
        }
    }
}

private const val MINUTES_PER_HOUR = 60

internal val AUTO_TURN_TIMER_OPTIONS = listOf(0, 15, 30, 60, 120)

internal fun autoTurnTimerLabel(minutes: Int): String = when {
    minutes <= 0 -> "不定时"
    minutes % MINUTES_PER_HOUR == 0 -> "${minutes / MINUTES_PER_HOUR} 小时"
    else -> "$minutes 分钟"
}

internal fun autoTurnRemainingLabel(minutes: Int): String = when {
    minutes >= MINUTES_PER_HOUR && minutes % MINUTES_PER_HOUR == 0 -> "${minutes / MINUTES_PER_HOUR} 小时"

    minutes > MINUTES_PER_HOUR ->
        "${minutes / MINUTES_PER_HOUR} 小时 ${minutes % MINUTES_PER_HOUR} 分钟"

    else -> "$minutes 分钟"
}
