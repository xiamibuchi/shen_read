package io.shenread.feature.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings

@Composable
internal fun ReaderPageTurnOptions(
    settings: ReaderSettings,
    supported: List<ReaderPageTurnEffect>,
    update: (ReaderSettings) -> Unit,
) {
    Text("翻页效果", style = MaterialTheme.typography.titleMedium)
    ReaderAppearanceChoices("阅读方式", supported, settings.pageTurnEffect, ::pageTurnLabel) {
        update(settings.copy(pageTurnEffect = it))
    }
    if (settings.pageTurnEffect !in supported) {
        Text("当前保存的效果「" + pageTurnLabel(settings.pageTurnEffect) + "」不适用于本书，请选择本书可用的方式。")
    } else if (settings.pageTurnEffect == ReaderPageTurnEffect.SCROLL) {
        Text("上下为连续纵向滚动；滚动停止后保存实际阅读位置。", style = MaterialTheme.typography.bodySmall)
    }
    Text("翻页间隔至少 0.2 秒；拖动与回拖实时响应。", style = MaterialTheme.typography.bodySmall)
}

private fun pageTurnLabel(effect: ReaderPageTurnEffect): String = when (effect) {
    ReaderPageTurnEffect.COVER -> "覆盖"
    ReaderPageTurnEffect.SLIDE -> "平移"
    ReaderPageTurnEffect.SCROLL -> "上下"
    ReaderPageTurnEffect.FADE -> "淡入"
    ReaderPageTurnEffect.NONE -> "无"
}
