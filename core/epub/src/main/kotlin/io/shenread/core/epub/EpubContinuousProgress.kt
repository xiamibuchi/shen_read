package io.shenread.core.epub

internal fun epubContinuousProgress(index: Int, count: Int, fraction: Double?): Double =
    (index + (fraction ?: 0.0).coerceIn(0.0, 1.0)) / count
