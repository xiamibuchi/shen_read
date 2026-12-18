package io.shenread.core.designsystem.component

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

val LocalReadingInteraction = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Observe input without consuming it; each modal restores its own callback on dismissal. */
@Composable
fun ReadingWindowInteractions(window: Window? = null) {
    val view = LocalView.current
    val target = window ?: generateSequence(view.parent) { it.parent }
        .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window ?: return
    ReadingWindowBrightness(target)
    val action = LocalReadingInteraction.current ?: return
    val current by rememberUpdatedState(action)
    DisposableEffect(target) {
        val original = target.callback
        val observer = object : Window.Callback by original {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN ||
                    event.actionMasked == MotionEvent.ACTION_UP
                ) {
                    current()
                }
                return original.dispatchTouchEvent(event)
            }
            override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_SCROLL) current()
                return original.dispatchGenericMotionEvent(event)
            }
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) current()
                return original.dispatchKeyEvent(event)
            }
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                original.onWindowFocusChanged(hasFocus)
                if (hasFocus) current()
            }
        }
        target.callback = observer
        onDispose { if (target.callback === observer) target.callback = original }
    }
}
