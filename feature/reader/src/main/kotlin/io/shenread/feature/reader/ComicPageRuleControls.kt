package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.comic.ComicPageRule
import io.shenread.core.model.settings.ComicSpreadMode
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.ui.component.ComicWideImageRuleRow
import io.shenread.core.ui.component.ReaderShortChoices
import io.shenread.core.ui.component.SettingsFormRow

@Composable
internal fun ComicPageRuleControls(
    controller: ComicPageRulesController,
    reading: ComicReadingController,
    settings: ReaderSettings,
    forBook: Boolean,
    updateGlobal: (ComicSpreadMode) -> Unit,
    closeSettings: () -> Unit,
) {
    val rules by controller.rules.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().testTag("comic-page-rules")) {
        ComicWideImageRuleRow(
            settings,
            { mode -> if (forBook) controller.setDefault(mode) else mode?.let(updateGlobal) },
            forBook = forBook,
            bookDefault = rules?.defaultMode,
        )
        if (forBook) CurrentComicImageRule(controller, reading, closeSettings)
    }
}

@Composable
private fun CurrentComicImageRule(
    controller: ComicPageRulesController,
    reading: ComicReadingController,
    closeSettings: () -> Unit,
) {
    val rules by controller.rules.collectAsStateWithLifecycle()
    val source = controller.source.collectAsStateWithLifecycle().value
    val display by reading.display.collectAsStateWithLifecycle()
    val pageRule = rules?.pages?.get(source) ?: ComicPageRule.FOLLOW_BOOK
    val pageNumber = display?.progress?.itemIndex?.plus(1)
    val tag = Modifier.testTag("comic-current-image-rule")
    Column(Modifier.fillMaxWidth()) {
        if (source == null) {
            SettingsFormRow(pageRuleTitle(pageNumber), "图片加载后可设置", modifier = tag)
        } else {
            ReaderShortChoices(
                pageRuleTitle(pageNumber),
                ComicPageRule.entries,
                pageRule,
                { it.label() },
                modifier = tag,
            ) {
                controller.setPage(source, it)
            }
        }
        TextButton(
            onClick = {
                controller.showWhole()
                closeSettings()
            },
            enabled = source != null,
            modifier = Modifier.align(Alignment.End).testTag("comic-preview-whole"),
        ) { Text("查看原图") }
    }
}

private fun pageRuleTitle(number: Int?) = if (number == null) "仅这张图" else "仅这张图（第 $number 张）"

private fun ComicPageRule.label(): String = when (this) {
    ComicPageRule.FOLLOW_BOOK -> "跟随本书"
    ComicPageRule.KEEP -> "整张图"
    ComicPageRule.SPLIT -> "强制拆页"
}
