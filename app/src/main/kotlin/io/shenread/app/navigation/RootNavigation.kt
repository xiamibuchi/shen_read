package io.shenread.app.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shenread.core.designsystem.component.*
import io.shenread.core.designsystem.window.ShenWindowWidth
import io.shenread.core.designsystem.window.currentShenWindowSize

/** Navigation belongs only to the three root pages, never to a reader or detail page. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun RootNavigation(
    selected: Int?,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val state = remember { RootNavigationState() }
    CompositionLocalProvider(
        LocalRootNavigation provides state,
        LocalContentColor provides MaterialTheme.colorScheme.onBackground,
    ) {
        BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            val wide = currentShenWindowSize().width == ShenWindowWidth.Expanded
            val safeBottom = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding()
            val pagePadding = if (wide) {
                PaddingValues(start = 72.dp)
            } else {
                PaddingValues(bottom = bottomNavigationHeight() + 1.dp + safeBottom)
            }
            CompositionLocalProvider(
                LocalRootPagePadding provides pagePadding,
                LocalRootPageChrome provides
                    { index -> RootPageNavigation(index, selected == index, wide, state, onSelect) },
            ) {
                content()
            }
        }
    }
}

/** Chrome belongs to its root page, so it stays below a covering reader and returns underneath it. */
@Composable
private fun RootPageNavigation(
    index: Int,
    active: Boolean,
    wide: Boolean,
    state: RootNavigationState,
    onSelect: (Int) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        if (wide) {
            Column(
                Modifier.align(Alignment.CenterStart).width(72.dp).fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surface)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start),
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(12.dp))
                RootItems(index, active && state.overlay == null, onSelect, true)
            }
        } else {
            RootBottomNavigation(
                index,
                active && state.overlay == null,
                onSelect,
                Modifier.align(Alignment.BottomCenter),
            )
        }
        state.overlay?.takeIf { index == 0 }?.let { draw ->
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = if (wide) 72.dp else 0.dp)) {
                draw()
            }
        }
    }
}

@Composable
private fun RootItems(selected: Int?, enabled: Boolean, onSelect: (Int) -> Unit, wide: Boolean) {
    val items = listOf(
        "书架" to ShenIcon.SHELF,
        "发现" to ShenIcon.EXPLORE,
        "设置" to ShenIcon.SETTINGS,
    )
    val item: @Composable (Int, Modifier) -> Unit = { index, modifier ->
        val (label, icon) = items[index]
        val colors = MaterialTheme.colorScheme
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val focused by interaction.collectIsFocusedAsState()
        val foreground = (if (selected == index) colors.primary else colors.onSurfaceVariant)
            .copy(alpha = if (pressed) 0.65f else 1f)
        val itemHeight = if (wide) maxOf(72.dp, bottomNavigationHeight()) else bottomNavigationHeight()
        Column(
            modifier.height(itemHeight)
                .border(2.dp, if (focused) colors.primary else Color.Transparent, MaterialTheme.shapes.small)
                .testTag("root-tab-" + index)
                .selectable(
                    selected = selected == index,
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Tab,
                    onClick = { onSelect(index) },
                )
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            ShenIcon(
                icon,
                null,
                Modifier.size(24.dp),
                tint = foreground,
                filled =
                    selected == index,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                label,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = foreground,
            )
        }
    }
    if (wide) {
        Column { items.indices.forEach { item(it, Modifier.fillMaxWidth()) } }
    } else {
        Row(Modifier.fillMaxWidth()) { items.indices.forEach { item(it, Modifier.weight(1f)) } }
    }
}

@Composable
private fun RootBottomNavigation(selected: Int?, enabled: Boolean, onSelect: (Int) -> Unit, modifier: Modifier) {
    Surface(
        modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.windowInsetsPadding(
                WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal,
                ),
            ),
        ) {
            HorizontalDivider()
            Row(Modifier.height(bottomNavigationHeight()), verticalAlignment = Alignment.CenterVertically) {
                RootItems(selected, enabled, onSelect, false)
            }
        }
    }
}

/** Icon, gap and vertical padding stay fixed; the label can grow with the system font size. */
@Composable
private fun bottomNavigationHeight(): Dp {
    val labelHeight = with(LocalDensity.current) { 16.sp.toDp() }
    return 44.dp + maxOf(16.dp, labelHeight)
}
