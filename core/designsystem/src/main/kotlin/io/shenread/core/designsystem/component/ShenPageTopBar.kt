package io.shenread.core.designsystem.component

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
fun ShenPageTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) =
    ShenPageTopBar(title, ShenPageExit.BACK, onBack, actions)

enum class ShenPageExit(val icon: ShenIcon, val label: String) {
    BACK(ShenIcon.BACK, "返回"),
    CLOSE(ShenIcon.CLOSE, "关闭"),
}

@Composable
fun ShenPageTopBar(title: String, exit: ShenPageExit, onExit: () -> Unit, actions: @Composable () -> Unit = {}) {
    ShenTopAppBar(
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        containerColor = MaterialTheme.colorScheme.background,
        navigationIcon = {
            ShenIconButton(onClick = onExit) {
                ShenIcon(exit.icon, exit.label, Modifier.size(20.dp))
            }
        },
        actions = { actions() },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShenTopAppBar(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    containerColor: Color = Color.Unspecified,
) {
    TopAppBar(
        title = title,
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = containerColor,
            scrolledContainerColor = containerColor,
        ),
    )
}
