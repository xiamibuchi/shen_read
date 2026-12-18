package io.shenread.feature.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.theme.ShenMotion

// At this luminance, black and white have equal contrast against the background.
private const val STATUS_ICON_CONTRAST_THRESHOLD = .179

/** Keep the reading viewport edge to edge while the menu reveals the status bar. */
@Composable
internal fun ReaderSystemBars(
    backgroundColor: Int,
    coverWindowAnimation: Boolean = true,
    showStatusBar: Boolean = false,
) {
    io.shenread.core.designsystem.component.CoverWindowAnimation(coverWindowAnimation)
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    val dialog = generateSequence(view.parent) { it.parent }.filterIsInstance<DialogWindowProvider>().firstOrNull()
    val window = dialog?.window ?: view.context.activity()?.window ?: return
    io.shenread.core.designsystem.component.ReadingWindowInteractions(window)
    val controller = remember(window, view) { WindowCompat.getInsetsController(window, view) }
    val bars = WindowInsetsCompat.Type.systemBars()
    val statusBar = WindowInsetsCompat.Type.statusBars()
    val visibleBefore = remember(window) {
        val insets = ViewCompat.getRootWindowInsets(view)
        listOf(
            statusBar,
            WindowInsetsCompat.Type.navigationBars(),
            WindowInsetsCompat.Type.captionBar(),
        )
            .fold(0) { mask, type -> if (insets?.isVisible(type) != false) mask or type else mask }
    }
    val oldLight = remember(window) { controller.isAppearanceLightStatusBars }
    val oldBehavior = remember(window) { controller.systemBarsBehavior }
    val apply by rememberUpdatedState {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars =
            androidx.core.graphics.ColorUtils.calculateLuminance(backgroundColor) > STATUS_ICON_CONTRAST_THRESHOLD
        if (showStatusBar) {
            controller.hide(bars and statusBar.inv())
            controller.show(statusBar)
        } else {
            controller.hide(bars)
        }
    }
    fun restore() {
        controller.isAppearanceLightStatusBars = oldLight
        controller.systemBarsBehavior = oldBehavior
        controller.hide(bars and visibleBefore.inv())
        controller.show(visibleBefore)
    }
    SideEffect {
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) apply()
    }
    DisposableEffect(window, owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) apply()
            if (event == Lifecycle.Event.ON_PAUSE) restore()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            restore()
        }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** Edge-attached chrome overlays the viewport: showing menus never repaginates the text. */
@Composable
internal fun ReaderChrome(
    title: String,
    position: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToc: () -> Unit,
    onAppearance: () -> Unit,
    onMore: () -> Unit,
    onSearch: (() -> Unit)?,
    onAudio: (() -> Unit)? = null,
    audioLabel: String = "听书",
    audioIcon: ShenIcon = ShenIcon.AUDIO,
    chapter: String? = null,
    headerColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onToggleDayNight: (() -> Unit)? = null,
    isNight: Boolean = false,
    quietPosition: String = position,
    background: Painter? = null,
    previousLabel: String = "上一章",
    nextLabel: String = "下一章",
    canPrevious: Boolean = true,
    canNext: Boolean = true,
    searchNavigation: @Composable () -> Unit = {},
) {
    val chrome = LocalReaderChrome.current
    val display = LocalReaderDisplaySettings.current
    val visibleChapter = chapter.takeIf { display.showChapterName }
    BackHandler(chrome.visible) { if (chrome.moreVisible) chrome.moreVisible = false else chrome.visible = false }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewport = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val paper = background ?: ColorPainter(MaterialTheme.colorScheme.surface)
        if (!chrome.visible) {
            ReaderPageHeader(title, visibleChapter, headerColor, Modifier)
            ReaderProgressLabel(
                quietPosition,
                headerColor,
                Modifier.align(Alignment.BottomEnd)
                    .fillMaxWidth(),
            )
        }
        if (chrome.visible) {
            Box(
                Modifier.fillMaxSize().testTag("reader-menu-dismiss").clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { chrome.visible = false },
            )
            ReaderTopBar(
                title,
                visibleChapter,
                onSearch,
                headerColor,
                Modifier.align(Alignment.TopCenter).readerMenuPaper(paper, viewport),
            ) {
                chrome.visible = false
                chrome.requestBack()
            }
            Surface(
                Modifier.align(
                    Alignment.BottomCenter,
                ).fillMaxWidth().testTag("reader-menu").readerMenuPaper(paper, viewport, bottom = true),
                color = Color.Transparent,
                contentColor = headerColor,
            ) {
                Column(
                    Modifier.windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                    ),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(contentColor = headerColor, onClick = {
                            chrome.visible = false
                            onPrevious()
                        }, enabled = canPrevious) { Text(previousLabel, fontSize = 11.sp) }
                        Text(
                            position,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(contentColor = headerColor, onClick = {
                            chrome.visible = false
                            onNext()
                        }, enabled = canNext) { Text(nextLabel, fontSize = 11.sp) }
                    }
                    searchNavigation()
                    AnimatedVisibility(
                        chrome.moreVisible,
                        enter = expandVertically(tween(ShenMotion.ReaderMenuEnterMs)) +
                            fadeIn(tween(ShenMotion.ReaderMenuEnterMs)),
                        exit = shrinkVertically(tween(ShenMotion.ReaderMenuExitMs)) +
                            fadeOut(tween(ShenMotion.ReaderMenuExitMs)),
                    ) {
                        Column {
                            chrome.moreContent?.invoke()
                            HorizontalDivider(color = headerColor.copy(alpha = .15f))
                        }
                    }
                    ReaderBottomActions(
                        onToc,
                        onToggleDayNight,
                        isNight,
                        onAudio,
                        audioLabel,
                        audioIcon,
                        onAppearance,
                        onMore,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderBottomActions(
    onToc: () -> Unit,
    onToggleDayNight: (() -> Unit)?,
    isNight: Boolean,
    onAudio: (() -> Unit)?,
    audioLabel: String,
    audioIcon: ShenIcon,
    onAppearance: () -> Unit,
    onMore: () -> Unit,
) {
    val chrome = LocalReaderChrome.current
    Row(Modifier.fillMaxWidth().height(64.dp)) {
        ReaderChromeButton(ShenIcon.TOC, "目录", Modifier.weight(1f)) {
            chrome.visible = false
            onToc()
        }
        onToggleDayNight?.let { action ->
            ReaderChromeButton(
                if (isNight) ShenIcon.SUN else ShenIcon.MOON,
                if (isNight) "日间" else "夜间",
                Modifier.weight(1f).testTag("reader-day-night"),
                action,
            )
        }
        if (onAudio != null) {
            ReaderChromeButton(audioIcon, audioLabel, Modifier.weight(1f)) {
                chrome.visible = false
                onAudio()
            }
        }
        ReaderChromeButton(ShenIcon.APPEARANCE, "外观", Modifier.weight(1f)) {
            chrome.visible = false
            onAppearance()
        }
        ReaderChromeButton(ShenIcon.MORE, "更多", Modifier.weight(1f)) {
            if (chrome.moreContent != null) chrome.moreVisible = !chrome.moreVisible else onMore()
        }
    }
}

@Composable
private fun ReaderChromeButton(icon: ShenIcon, label: String, modifier: Modifier, action: () -> Unit) {
    Column(
        modifier.fillMaxHeight().clickable(onClick = action),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        ShenIcon(icon, null, Modifier.size(22.dp))
        Spacer(Modifier.height(5.dp))
        Text(label, fontSize = 10.sp, lineHeight = 12.sp)
    }
}

@Composable
private fun ReaderTopBar(
    title: String,
    chapter: String?,
    onSearch: (() -> Unit)?,
    ink: Color,
    modifier: Modifier,
    onBack: () -> Unit,
) {
    val chrome = LocalReaderChrome.current
    val sourceEvent = LocalReaderSourceEvent.current
    Surface(
        modifier.fillMaxWidth().testTag("reader-top-menu"),
        color = Color.Transparent,
        contentColor = ink,
    ) {
        Row(
            Modifier.windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
                .height(58.dp).testTag("reader-top-menu-content"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShenIconButton(onClick = {
                onBack()
            }) { ShenIcon(ShenIcon.BACK, "返回书架", Modifier.size(20.dp)) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.combinedClickable(
                        interactionSource = null,
                        indication = null,
                        onClick = { sourceEvent("clickBookName", title) },
                        onLongClick = { sourceEvent("longClickBookName", title) },
                    ),
                )
                chapter?.takeIf { it.isNotBlank() && it != title }?.let {
                    Text(it, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (onSearch !=
                null
            ) {
                ShenIconButton(onClick = {
                    chrome.visible = false
                    onSearch()
                }, Modifier.testTag("book-search-open")) {
                    ShenIcon(ShenIcon.SEARCH, "书内搜索", Modifier.size(20.dp))
                }
            }
            LocalReaderSourceAction.current?.let { action ->
                Text(
                    "书源按钮",
                    Modifier.heightIn(min = 48.dp)
                        .combinedClickable(
                            interactionSource = null,
                            indication = null,
                            onClick = action.click,
                            onLongClick = action.longClick,
                        )
                        .padding(horizontal = 8.dp, vertical = 14.dp),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            LocalReaderShelfAction.current?.let { action ->
                TextButton(
                    onClick = action.toggle,
                    enabled = action.onShelf != null && !action.busy,
                    modifier = Modifier.testTag("reader-shelf-toggle"),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(if (action.onShelf == true) "移出书架" else "加入书架", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun ReaderPageHeader(title: String, chapter: String?, color: Color, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().windowInsetsPadding(
            LocalReaderInsets.current.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        )
            .height(READING_HEADER_HEIGHT).padding(horizontal = 20.dp).testTag("reader-page-header"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            title,
            Modifier.weight(1f),
            color = color.copy(alpha = .65f),
            fontSize = 10.sp,
            lineHeight = 12.sp,
            style = MaterialTheme.typography.labelSmall.copy(
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        chapter?.takeIf { it.isNotBlank() && it != title }?.let {
            Text(
                it,
                Modifier.weight(1f),
                color = color.copy(alpha = .65f),
                fontSize = 10.sp,
                lineHeight = 12.sp,
                style = MaterialTheme.typography.labelSmall.copy(
                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                ),
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal val READING_HEADER_HEIGHT = 16.dp

// The viewport reserves this space in both modes so toggling auto turn keeps pagination stable.
internal val READING_FOOTER_HEIGHT = 32.dp

@Composable
internal fun ReaderProgressLabel(position: String, color: Color, modifier: Modifier) {
    Row(
        modifier.testTag("reader-page-footer").readerFooterInsets()
            .height(READING_FOOTER_HEIGHT).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (LocalReaderDisplaySettings.current.showTimeBattery) {
            ReaderTimeBattery(color.copy(alpha = .65f))
        }
        Text(
            position,
            Modifier.weight(1f).testTag("reader-reading-progress"),
            style = MaterialTheme.typography.labelSmall.copy(
                lineHeight = 14.sp,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            color = color,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Expanded controls cover text; quiet page labels have no background layer. */
private fun Modifier.readerMenuPaper(painter: Painter, viewport: Size, bottom: Boolean = false) = drawBehind {
    clipRect { translate(top = if (bottom) size.height - viewport.height else 0f) { with(painter) { draw(viewport) } } }
}
