package io.shenread.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsHome(onSection: (SettingsSection) -> Unit) {
    SettingsGroup("界面", listOf(SettingsSection.APPEARANCE), onSection)
    SettingsGroup("隐私", listOf(SettingsSection.PRIVACY), onSection)
    SettingsGroup(
        "阅读",
        listOf(SettingsSection.READING, SettingsSection.ALOUD, SettingsSection.TRANSLATION, SettingsSection.DICTIONARY),
        onSection,
    )
    SettingsGroup(
        "内容管理",
        listOf(SettingsSection.SOURCES, SettingsSection.DOWNLOADS, SettingsSection.STORAGE),
        onSection,
    )
    SettingsGroup("数据与同步", listOf(SettingsSection.BACKUP, SettingsSection.SYNC, SettingsSection.LAN), onSection)
}

@Composable
private fun SettingsGroup(title: String, sections: List<SettingsSection>, onSection: (SettingsSection) -> Unit) {
    Text(
        title,
        Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    sections.forEach { section ->
        Row(
            Modifier.fillMaxWidth().testTag("settings-section-" + section.name)
                .clickable { onSection(section) }.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(section.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    section.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text("›", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleLarge)
        }
    }
}
