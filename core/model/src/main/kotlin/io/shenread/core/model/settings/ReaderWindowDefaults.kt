package io.shenread.core.model.settings

/** Resolve defaults from the app window's short side, independent of rotation or keyboard. */
fun ReaderSettings.forReaderWindow(shortSideDp: Int): ReaderSettings = if (useDefaultTextSize &&
    textSizeSp == PHONE_TEXT_SP &&
    shortSideDp >= TABLET_WINDOW_DP
) {
    copy(textSizeSp = TABLET_TEXT_SP)
} else {
    this
}

private const val PHONE_TEXT_SP = 18f
private const val TABLET_TEXT_SP = 22f
private const val TABLET_WINDOW_DP = 600
