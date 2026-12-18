package io.shenread.feature.bookshelf

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import io.shenread.core.designsystem.component.LocalRootPagePadding
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.ShenInlineTextField
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.theme.ShenTheme
import io.shenread.core.model.book.BookGroup
import io.shenread.core.ui.component.BOOK_COVER_ASPECT_RATIO

private const val FOLDER_DIM_AMOUNT = 0.32f

@Composable
internal fun ShelfFolderWindow(
    group: BookGroup,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
    onTogglePrivate: () -> Unit = {},
    dragState: ShelfDragState? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = { if (dragState?.preview == null && dragState?.pending != true) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val focus = LocalFocusManager.current
        val escaped = dragState?.folderExited == true
        val visibility by animateFloatAsState(if (escaped) 0f else 1f, label = "folder-drag-collapse")
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window, escaped) {
            window?.setDimAmount(if (escaped) 0f else FOLDER_DIM_AMOUNT)
            onDispose { window?.setDimAmount(FOLDER_DIM_AMOUNT) }
        }
        var barHeight by remember { mutableIntStateOf(0) }
        val reservedBottom = if (bottomBar == null) 0.dp else with(LocalDensity.current) { barHeight.toDp() }
        val rootPadding = LocalRootPagePadding.current
        val direction = LocalLayoutDirection.current
        Box(Modifier.fillMaxSize()) {
            BoxWithConstraints(
                Modifier.fillMaxSize().padding(bottom = reservedBottom)
                    .windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.matchParentSize().testTag("folder-dismiss-area")
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClickLabel = "关闭分组",
                            onClick = {
                                if (dragState?.preview == null && dragState?.pending != true) {
                                    focus.clearFocus()
                                    onDismiss()
                                }
                            },
                        ),
                )
                val width = minOf(maxWidth, 560.dp)
                val header = 64.dp
                val height = minOf(width / BOOK_COVER_ASPECT_RATIO, (maxHeight - header).coerceAtLeast(0.dp))
                Column(
                    Modifier.width(width).height(header + height)
                        .onGloballyPositioned {
                            dragState?.folderBounds = Rect(
                                it.positionOnScreen(),
                                Size(it.size.width.toFloat(), it.size.height.toFloat()),
                            )
                        }
                        .graphicsLayer { alpha = visibility }
                        .pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }.testTag("folder-window"),
                ) {
                    ShelfFolderName(group, onRename, onTogglePrivate, Modifier.fillMaxWidth().height(header))
                    Surface(
                        Modifier.fillMaxWidth().height(height).testTag("folder-panel")
                            .onGloballyPositioned {
                                dragState?.panelBounds = Rect(
                                    it.positionOnScreen(),
                                    Size(it.size.width.toFloat(), it.size.height.toFloat()),
                                )
                            },
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surface,
                        content = content,
                    )
                }
                if (dragState != null) ShelfDragOverlay(dragState)
            }
            bottomBar?.let { bar ->
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .padding(
                            start = rootPadding.calculateStartPadding(direction),
                            end = rootPadding.calculateEndPadding(direction),
                        ).onSizeChanged { barHeight = it.height },
                ) {
                    bar()
                }
            }
        }
    }
}

@Composable
// The folder name, gestures, and edit state act on the same text field.
@Suppress("CognitiveComplexMethod")
private fun ShelfFolderName(
    group: BookGroup,
    onRename: (String) -> Unit,
    onTogglePrivate: () -> Unit,
    modifier: Modifier,
) {
    var editing by rememberSaveable(group.id) { mutableStateOf(false) }
    var draft by rememberSaveable(group.id, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(group.name))
    }
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var hadFocus by remember { mutableStateOf(false) }
    var original by rememberSaveable(group.id) { mutableStateOf(group.name) }
    LaunchedEffect(group.name) {
        if (group.name != original) {
            original = group.name
            editing = false
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    LaunchedEffect(editing) {
        if (editing) {
            requester.requestFocus()
            keyboard?.show()
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (editing) {
            Row(
                Modifier.fillMaxWidth().background(
                    ShenTheme.colors.coverScrim.copy(alpha = 0.25f),
                    MaterialTheme.shapes.medium,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.width(48.dp))
                ShenInlineTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).wrapContentHeight()
                        .testTag("folder-name-editor").semantics { contentDescription = "分组名称" }
                        .focusRequester(requester).onFocusChanged {
                            if (it.isFocused) {
                                hadFocus = true
                            } else if (hadFocus && editing) {
                                hadFocus = false
                                if (draft.text.trim() == group.name) editing = false else onRename(draft.text)
                            }
                        },
                    textStyle = MaterialTheme.typography.titleLarge.copy(
                        color = ShenTheme.colors.onCoverImage,
                        textAlign = TextAlign.Center,
                    ),
                    cursorColor = ShenTheme.colors.onCoverImage,
                    onDone = {
                        focus.clearFocus()
                        keyboard?.hide()
                    },
                )
                ShenIconButton(onClick = {
                    draft = TextFieldValue("")
                    requester.requestFocus()
                }, Modifier.size(48.dp)) {
                    ShenIcon(ShenIcon.CLOSE, "清空分组名", Modifier.size(20.dp), tint = ShenTheme.colors.onCoverImage)
                }
            }
        } else {
            FolderTitleLayout {
                Text(
                    group.name,
                    Modifier.heightIn(min = 48.dp).testTag("folder-name")
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClickLabel = "重命名分组",
                        ) {
                            draft = TextFieldValue(group.name, TextRange(0, group.name.length))
                            editing = true
                        }.wrapContentHeight(),
                    style = MaterialTheme.typography.titleLarge,
                    color = ShenTheme.colors.onCoverImage,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = onTogglePrivate) {
                    Text(if (group.isPrivate) "取消私密" else "设为私密", color = ShenTheme.colors.onCoverImage)
                }
            }
        }
    }
}

@Composable
private fun FolderTitleLayout(content: @Composable () -> Unit) {
    Layout(content = content, modifier = Modifier.fillMaxWidth()) { (title, action), constraints ->
        val width = constraints.maxWidth
        val button = action.measure(constraints.copy(minWidth = 0, maxWidth = width / 2))
        // Reserve the same width on both sides so the title shares the editor's center.
        val titleWidth = width - 2 * button.width
        val name = title.measure(constraints.copy(minWidth = titleWidth, maxWidth = titleWidth))
        val height = constraints.constrainHeight(maxOf(name.height, button.height))
        layout(width, height) {
            name.placeRelative(button.width, (height - name.height) / 2)
            button.placeRelative(width - button.width, (height - button.height) / 2)
        }
    }
}
