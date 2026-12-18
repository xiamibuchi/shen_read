package io.shenread.core.epub

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

/** A popped entry is CREATED before its exit finishes; keep its Fragment view until disposal. */
@Composable
internal fun epubRenderMaxLifecycle(): Lifecycle.State {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    // The Activity's FragmentManager still caps background/destroyed hosts independently.
    return maxOf(state, Lifecycle.State.STARTED)
}
