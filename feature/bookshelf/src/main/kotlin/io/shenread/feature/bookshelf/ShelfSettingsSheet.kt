package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.model.book.ShelfDensity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
// The visible rows and the setting each row changes are kept together.
@Suppress("CognitiveComplexMethod")
internal fun ShelfSettingsSheet(model: BookshelfViewModel, onDismiss: () -> Unit) {
    val list by model.listMode.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val density by model.density.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val titleLines by model.titleLines.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val showAuthor by model.showAuthor.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val showDetails by model.showDetails.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val showMainBadge by model.showMainBadge.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    EdgeToEdgeSheet(onDismissRequest = onDismiss) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val contentWidth = maxWidth.coerceAtMost(640.dp)
            Column(
                Modifier.width(contentWidth).align(Alignment.Center).heightIn(
                    max = if (maxWidth >=
                        600.dp
                    ) {
                        720.dp
                    } else {
                        640.dp
                    },
                )
                    .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            ) {
                Text(
                    "书架设置",
                    Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(8.dp))
                ShelfFilterOptions("布局", listOf(false, true), list, { if (it) "列表" else "网格" }, model::setListMode)
                ShelfFilterOptions(
                    "密度",
                    ShelfDensity.entries,
                    density,
                    { if (it == ShelfDensity.COMPACT) "紧凑" else "普通" },
                    model::setDensity,
                )
                ShelfFilterOptions("标题行数", listOf(0, 1, 2, 3), titleLines, {
                    if (it ==
                        0
                    ) {
                        "隐藏"
                    } else {
                        "$it 行"
                    }
                }, model::setTitleLines)
                if (list) ShelfSwitchOption("列表显示作者", showAuthor, model::setShowAuthor)
                ShelfSwitchOption("显示详细信息", showDetails, model::setShowDetails)
                ShelfSwitchOption("显示右上角状态和未读数字", showMainBadge, model::setShowMainBadge)
            }
        }
    }
}
