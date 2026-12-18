package io.shenread.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import io.shenread.core.designsystem.theme.ShenStyle

val LocalImmersiveSheets = compositionLocalOf { false }
val LocalSheetPane = compositionLocalOf<IntRect?> { null }

/** Shared, full-width sheet surface. Insets pad controls, never the outer sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EdgeToEdgeSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    showHandle: Boolean = true,
    maxWidth: Dp = Dp.Unspecified,
    content: @Composable ColumnScope.() -> Unit,
) {
    LocalSheetPane.current?.let { pane ->
        SheetInPane(pane, onDismissRequest, showHandle, content)
        return
    }
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        modifier = Modifier.testTag("edge-sheet-surface"),
        sheetMaxWidth = maxWidth,
        shape = RoundedCornerShape(topStart = ShenStyle.CornerSheet.dp, topEnd = ShenStyle.CornerSheet.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        contentWindowInsets = { WindowInsets(0) },
        dragHandle = if (showHandle) ({ SheetHandle() }) else null,
    ) {
        SheetImmersiveBars()
        ReadingWindowInteractions()
        Column(
            Modifier.fillMaxWidth().windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
            ),
            content = content,
        )
    }
}

@Composable
private fun SheetInPane(
    pane: IntRect,
    onDismissRequest: () -> Unit,
    showHandle: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        SheetImmersiveBars()
        ReadingWindowInteractions()
        val density = LocalDensity.current
        val paneWidth = with(density) { pane.width.toDp() }
        val paneHeight = with(density) { pane.height.toDp() }
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.matchParentSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = .32f))
                    .clickable(interactionSource = null, indication = null, onClick = onDismissRequest),
            )
            Box(
                Modifier.absoluteOffset { IntOffset(pane.left, pane.top) }.size(paneWidth, paneHeight),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Surface(
                    Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(max = paneHeight)
                        .testTag("edge-sheet-surface")
                        .semantics {
                            dismiss {
                                onDismissRequest()
                                true
                            }
                        }
                        .pointerInput(Unit) { detectTapGestures(onTap = {}) },
                    shape = RoundedCornerShape(topStart = ShenStyle.CornerSheet.dp, topEnd = ShenStyle.CornerSheet.dp),
                ) {
                    Column(Modifier.fillMaxWidth().safeDrawingPadding()) {
                        if (showHandle) SheetHandle()
                        content()
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetHandle() {
    Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(28.dp, 3.dp).clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
    }
}

@Composable
private fun SheetImmersiveBars() {
    val immersive = LocalImmersiveSheets.current
    val view = LocalView.current
    DisposableEffect(view, immersive) {
        val window = generateSequence(view.parent) { it.parent }.filterIsInstance<DialogWindowProvider>()
            .firstOrNull()?.window
        val hide = {
            if (immersive && window != null) {
                window.insetsController?.apply {
                    systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(android.view.WindowInsets.Type.systemBars())
                }
            }
        }
        val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (focused) hide() }
        hide()
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose {
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
        }
    }
}
