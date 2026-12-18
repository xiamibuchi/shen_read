package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.shenread.core.ui.component.BOOK_COVER_ASPECT_RATIO

/** Audio, article media and speech share one listening layout; the excerpt is a speech capability. */
@Composable
internal fun PlaybackListeningSummary(
    title: String,
    cover: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    excerpt: String? = null,
    coverWidth: Dp = 152.dp,
) {
    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        cover(Modifier.widthIn(max = coverWidth).fillMaxWidth().aspectRatio(BOOK_COVER_ASPECT_RATIO))
        Text(
            title,
            Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.titleLarge,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (excerpt != null) {
            Text(
                excerpt,
                Modifier.fillMaxWidth(),
                minLines = 3,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Keep the transport in the first viewport when the available window becomes wide and short. */
@Composable
internal fun PlaybackListeningLayout(
    modifier: Modifier = Modifier,
    summary: @Composable (compact: Boolean) -> Unit,
    controls: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier) {
        if (maxWidth >= 600.dp && maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Box(
                    Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) { summary(true) }
                Column(
                    Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) { controls() }
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                summary(false)
                controls()
            }
        }
    }
}
