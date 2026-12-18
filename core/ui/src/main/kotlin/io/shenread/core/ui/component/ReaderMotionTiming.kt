package io.shenread.core.ui.component

import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.withContext

internal object ReaderMotionTiming : MotionDurationScale {
    override val scaleFactor: Float = 1f
}

@Composable
internal fun readerFlingBehavior(delegate: TargetedFlingBehavior): TargetedFlingBehavior = remember(delegate) {
    object : TargetedFlingBehavior {
        override suspend fun ScrollScope.performFling(
            initialVelocity: Float,
            onRemainingScrollOffsetUpdate: (Float) -> Unit,
        ): Float = withContext(ReaderMotionTiming) {
            with(delegate) { performFling(initialVelocity, onRemainingScrollOffsetUpdate) }
        }
    }
}
