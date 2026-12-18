package io.shenread.core.ui.component

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.FilterChip
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.theme.ShenTheme
import io.shenread.core.model.settings.*
import io.shenread.core.ui.component.ReaderBackgroundLayer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderBackgroundSheet(
    settings: ReaderSettings,
    update: (ReaderSettings) -> Unit,
    images: List<ReaderImageAsset>,
    imagePath: (String) -> String?,
    importImage: (android.net.Uri) -> Unit,
    deleteImage: (String) -> Unit,
    message: String? = null,
    onDismiss: () -> Unit,
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(importImage) }
    EdgeToEdgeSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = LocalConfiguration.current.screenHeightDp.dp * MAX_SHEET_FRACTION)
                .verticalScroll(rememberScrollState()).padding(20.dp).testTag("reader-background-settings"),
        ) {
            Text("背景", style = MaterialTheme.typography.titleMedium)
            message?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1f).testTag("background-solids")) {
                    Text("纯色", style = MaterialTheme.typography.labelMedium)
                    BackgroundChoice(ReaderBackgroundPresets.appTheme, settings, update, false)
                    ReaderBackgroundPresets.solid.forEach { background ->
                        BackgroundChoice(background, settings, update, false)
                    }
                }
                Column(Modifier.weight(1f).testTag("background-textures")) {
                    Text("质感", style = MaterialTheme.typography.labelMedium)
                    ReaderBackgroundPresets.textured.forEach { background ->
                        BackgroundChoice(background, settings, update, true)
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("自定义图片", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton(
                    onClick = { picker.launch(arrayOf("image/*")) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("reader-import-background"),
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Row(
                        Modifier.height(34.dp).background(ShenTheme.colors.primarySoft, MaterialTheme.shapes.small)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ShenIcon(ShenIcon.ADD, null, Modifier.size(14.dp), tint = ShenTheme.colors.onPrimarySoft)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "添加图片",
                            style = MaterialTheme.typography.labelLarge,
                            color = ShenTheme.colors.onPrimarySoft,
                        )
                    }
                }
            }
            if (images.isEmpty()) {
                Text(
                    "还没有自定义图片，可从相册选择一张作为阅读背景。",
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            CustomBackgroundImages(settings, update, images, imagePath, deleteImage)
            if (settings.resolvedBackground().imageId != null) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        ReaderImageMode.FILL to "填充",
                        ReaderImageMode.FIT to "适应",
                        ReaderImageMode.TILE to "平铺",
                    ).forEach { (mode, label) ->
                        FilterChip(
                            settings.resolvedBackground().imageMode == mode,
                            {
                                update(settings.copy(background = settings.resolvedBackground().copy(imageMode = mode)))
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomBackgroundImages(
    settings: ReaderSettings,
    update: (ReaderSettings) -> Unit,
    images: List<ReaderImageAsset>,
    imagePath: (String) -> String?,
    deleteImage: (String) -> Unit,
) {
    images.forEach { image ->
        val background = ReaderBackgroundPresets.white.copy(
            id = "image-" + image.id.take(16),
            name = image.name,
            imageId = image.id,
            opacity = CUSTOM_IMAGE_OPACITY,
        )
        ImageBackgroundRow(
            background = background,
            image = imagePath(image.id),
            selected = settings.resolvedBackground().id == background.id,
            choose = { update(settings.copy(background = background, nightMode = false)) },
            delete = { deleteImage(image.id) },
        )
    }
}

@Composable
private fun ImageBackgroundRow(
    background: ReaderBackground,
    image: String?,
    selected: Boolean,
    choose: () -> Unit,
    delete: () -> Unit,
) {
    val shape = MaterialTheme.shapes.small
    Row(
        Modifier.fillMaxWidth().clip(shape)
            .then(if (selected) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = .06f)) else Modifier)
            .clickable(onClick = choose).padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(40.dp).clip(shape)
                .border(
                    if (selected) 2.dp else 1.dp,
                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    shape,
                ),
        ) {
            ReaderBackgroundLayer(background, image, Modifier.fillMaxSize())
        }
        Text(
            background.name,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected) {
            Text("使用中", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        TextButton(onClick = delete) { Text("删除", color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun BackgroundChoice(
    background: ReaderBackground,
    settings: ReaderSettings,
    update: (ReaderSettings) -> Unit,
    large: Boolean,
) {
    val selectedId = settings.resolvedBackground().id
    val selected = if (background.followAppTheme) {
        settings.resolvedBackground().followAppTheme
    } else {
        selectedId == background.id && !settings.resolvedBackground().followAppTheme
    }
    val choose = { update(settings.copy(background = background, nightMode = false)) }
    val shape = MaterialTheme.shapes.small
    Column(Modifier.fillMaxWidth().clickable(onClick = choose).padding(vertical = 8.dp)) {
        if (large) {
            Box(
                Modifier.fillMaxWidth().height(72.dp).clip(shape)
                    .border(
                        if (selected) 2.dp else 1.dp,
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        shape,
                    ),
            ) {
                ReaderBackgroundLayer(background, null, Modifier.fillMaxSize())
            }
            Text(background.name, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
        } else {
            Row(
                Modifier.heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.size(32.dp).clip(shape).border(
                        if (selected) 2.dp else 1.dp,
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        shape,
                    ),
                ) {
                    ReaderBackgroundLayer(background, null, Modifier.fillMaxSize())
                }
                Text(background.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            }
        }
    }
}

private const val MAX_SHEET_FRACTION = .8f
private const val CUSTOM_IMAGE_OPACITY = .3f
