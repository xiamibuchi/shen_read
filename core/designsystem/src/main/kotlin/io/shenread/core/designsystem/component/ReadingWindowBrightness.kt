package io.shenread.core.designsystem.component

import android.view.Window
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.WeakHashMap

/** null outside reading, -1 follows Android, otherwise a window-only brightness override. */
val LocalReadingBrightness = staticCompositionLocalOf<Float?> { null }
val LocalReadingBrightnessPreview = staticCompositionLocalOf<((Float?) -> Unit)?> { null }

@Composable
internal fun ReadingWindowBrightness(window: Window) {
    val brightness = LocalReadingBrightness.current ?: return
    val owner = LocalLifecycleOwner.current
    val token = remember(window) { Any() }
    val current by rememberUpdatedState(brightness)
    DisposableEffect(window, owner, token) {
        ReadingBrightnessOwners.add(window, token)
        fun apply() = ReadingBrightnessOwners.update(
            window,
            token,
            current.takeIf { owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
        )
        val observer = LifecycleEventObserver { _, _ -> apply() }
        owner.lifecycle.addObserver(observer)
        apply()
        onDispose {
            owner.lifecycle.removeObserver(observer)
            ReadingBrightnessOwners.remove(window, token)
        }
    }
    SideEffect {
        ReadingBrightnessOwners.update(
            window,
            token,
            brightness.takeIf { owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
        )
    }
}

/** Overlapping reader destinations release only their own override. Main-thread only. */
object ReadingBrightnessOwners {
    private data class Entry(val original: Float, val owners: MutableMap<Any, Float?> = linkedMapOf())
    private val windows = WeakHashMap<Window, Entry>()
    fun add(window: Window, token: Any) {
        windows.getOrPut(window) { Entry(window.attributes.screenBrightness) }.owners[token] = null
    }
    fun update(window: Window, token: Any, brightness: Float?) {
        val entry = windows[window] ?: return
        if (token !in entry.owners) return
        entry.owners[token] = brightness
        apply(window, entry)
    }
    fun remove(window: Window, token: Any) {
        val entry = windows[window] ?: return
        entry.owners.remove(token)
        apply(window, entry)
        if (entry.owners.isEmpty()) windows.remove(window)
    }
    private fun apply(window: Window, entry: Entry) {
        val value = entry.owners.values.lastOrNull { it != null } ?: entry.original
        if (window.attributes.screenBrightness == value) return
        window.attributes = window.attributes.apply { screenBrightness = value }
    }
}
