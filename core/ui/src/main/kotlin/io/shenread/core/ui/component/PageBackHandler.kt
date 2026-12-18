package io.shenread.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState

/** Register before page content so local panels and selection handlers can take precedence. */
@Composable
fun PageBackHandler(onBack: () -> Unit) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    NavigationBackHandler(
        state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
        isBackEnabled = lifecycle.isAtLeast(Lifecycle.State.RESUMED),
        // Keep the page stationary during the gesture; only completion starts the normal pop animation.
        onBackCompleted = onBack,
    )
}
