package io.shenread.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Keeps surrounding content in place when an indeterminate operation starts or finishes. */
@Composable
fun StableLinearProgress(visible: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(3.dp)) {
        if (visible) ShenLinearProgress(Modifier.fillMaxWidth().height(3.dp))
    }
}
