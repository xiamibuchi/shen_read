package io.shenread.feature.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.shenread.core.designsystem.component.LocalReadingBrightness
import io.shenread.core.designsystem.component.LocalReadingBrightnessPreview
import io.shenread.core.designsystem.component.LocalReadingInteraction
import io.shenread.core.model.settings.*
import io.shenread.core.ui.component.ReaderScreenTimeoutSheet

internal val LocalReaderDisplaySettings = staticCompositionLocalOf { ReaderSettings() }
internal val LocalReaderScreenTimeAction = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun ReaderReadingEnvironment(settings: ReaderSettings, content: @Composable () -> Unit) {
    val model: ReaderAppearanceViewModel = hiltViewModel(key = "reader-appearance-global")
    var timeout by remember { mutableStateOf(false) }
    var brightnessPreview by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(settings.followSystemBrightness, settings.brightness) { brightnessPreview = null }
    val brightness = brightnessPreview ?: if (settings.followSystemBrightness) -1f else settings.brightness
    val interaction = rememberScreenLease(settings.screenTimeout)
    CompositionLocalProvider(
        LocalReaderDisplaySettings provides settings,
        LocalReadingBrightness provides brightness,
        LocalReadingBrightnessPreview provides { brightnessPreview = it },
        LocalReaderScreenTimeAction provides { timeout = true },
        LocalReadingInteraction provides interaction,
    ) {
        io.shenread.core.designsystem.component.ReadingWindowInteractions(
            LocalContext.current.readingActivity()?.window,
        )
        Box(Modifier.fillMaxSize()) {
            content()
            if (settings.eyeComfort) {
                Canvas(Modifier.matchParentSize().testTag("reader-eye-comfort")) {
                    drawRect(
                        Color(
                            WARM_FILTER,
                        ).copy(alpha = if (settings.isNightReading()) NIGHT_FILTER_ALPHA else DAY_FILTER_ALPHA),
                    )
                }
            }
        }
        if (timeout) ReaderScreenTimeoutSheet(settings, { model.update(settings, it) }) { timeout = false }
    }
}

@Composable
internal fun rememberScreenLease(timeout: ReaderScreenTimeout): () -> Unit {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val controls = LocalReaderPageTurn.current
    val autoTurn = controls?.autoTurn == true && !controls.pausedByUser
    val window = remember(context) { context.readingActivity()?.window }
    val token = remember(window) { Any() }
    val lease =
        remember(window, token) {
            ReaderScreenLease(scope, false) { ReaderWindowAwakeOwners.update(window, token, it) }
        }
    SideEffect {
        lease.configure(timeout, owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), autoTurn)
    }
    DisposableEffect(owner, lease) {
        ReaderWindowAwakeOwners.add(window, token)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> lease.setActive(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> lease.setActive(false)
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            lease.release()
            ReaderWindowAwakeOwners.remove(window, token)
        }
    }
    return lease::interaction
}

private tailrec fun Context.readingActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.readingActivity()
    else -> null
}

private const val WARM_FILTER = 0xffffb65c
private const val DAY_FILTER_ALPHA = .09f
private const val NIGHT_FILTER_ALPHA = .04f
