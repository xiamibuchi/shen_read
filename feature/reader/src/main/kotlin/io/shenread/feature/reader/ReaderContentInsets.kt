package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

internal val LocalReaderInsets = compositionLocalOf { WindowInsets(0, 0, 0, 0) }

@Composable
internal fun Modifier.readerFooterInsets(): Modifier =
    windowInsetsPadding(LocalReaderInsets.current.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))

/** Menus own their keyboard insets; neither their IME nor transient bars resize the paper behind them. */
@Composable
internal fun readerContentInsets(): WindowInsets = WindowInsets.displayCutout
    .union(WindowInsets.captionBar)
