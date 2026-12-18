package io.shenread.feature.reader

import android.view.Window
import android.view.WindowManager
import java.util.WeakHashMap

/** Reader destinations can overlap during cover transitions; one cannot release another's lease. */
internal object ReaderWindowAwakeOwners {
    private data class Entry(val original: Boolean, val owners: MutableMap<Any, Boolean> = mutableMapOf())
    private val windows = WeakHashMap<Window, Entry>()
    fun add(window: Window?, token: Any) {
        if (window == null) return
        windows.getOrPut(window) {
            Entry(window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        }.owners[token] =
            false
    }
    fun update(window: Window?, token: Any, keep: Boolean) {
        val entry = windows[window] ?: return
        if (token !in entry.owners) return
        entry.owners[token] = keep
        apply(window, entry)
    }
    fun remove(window: Window?, token: Any) {
        val entry = windows[window] ?: return
        entry.owners.remove(token)
        apply(window, entry)
        if (entry.owners.isEmpty()) windows.remove(window)
    }
    private fun apply(window: Window?, entry: Entry) {
        if (entry.original ||
            entry.owners.values.any { it }
        ) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
