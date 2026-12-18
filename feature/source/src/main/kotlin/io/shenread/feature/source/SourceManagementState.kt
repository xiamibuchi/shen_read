package io.shenread.feature.source

import androidx.lifecycle.SavedStateHandle

/** Survives the Loading/Ready composition boundary and Activity/process recreation. */
class SourceManagementState(private val saved: SavedStateHandle) {
    val query = saved.getStateFlow("source_management_query", "")
    val selecting = saved.getStateFlow("source_management_selecting", false)
    val selected = saved.getStateFlow("source_management_selected", arrayListOf<String>())

    fun setQuery(value: String) {
        saved["source_management_query"] = value
    }

    fun toggleMode() {
        saved["source_management_selecting"] = !selecting.value
        setSelected(emptySet())
    }

    fun exit() {
        saved["source_management_selecting"] = false
        setSelected(emptySet())
    }

    fun enter(urls: Set<String>) {
        saved["source_management_selecting"] = true
        setSelected(urls)
    }

    fun setSelected(urls: Set<String>) {
        saved["source_management_selected"] = ArrayList(urls)
    }

    fun toggle(url: String) {
        val current = selected.value.toSet()
        setSelected(if (url in current) current - url else current + url)
    }

    /** Called only for an actual repository snapshot, never a loading/error placeholder. */
    fun reconcileAvailable(urls: Set<String>) {
        val retained = selected.value.filter { it in urls }
        if (retained.size != selected.value.size) setSelected(retained.toSet())
    }
}
