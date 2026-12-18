package io.shenread.core.designsystem.component
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import io.shenread.core.designsystem.R
/** Full-screen pages cover/uncover; drawers animate their own content instead. */
@Composable
fun CoverWindowAnimation(enabled: Boolean = true, animateExit: Boolean = true) {
    val view = LocalView.current
    val window = generateSequence(view.parent) {
        it.parent
    }.filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
    val animations = when {
        !enabled -> 0
        animateExit -> R.style.ShenRead_CoverWindowAnimations
        else -> R.style.ShenRead_CoverWindowEnterOnly
    }
    SideEffect {
        if (window != null && window.attributes.windowAnimations != animations) {
            window.setWindowAnimations(animations)
        }
    }
}
