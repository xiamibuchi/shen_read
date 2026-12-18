package io.shenread.feature.reader.media

import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player

/** Changes only the media session's presentation, keeping the player's sources and position. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class NotificationPlayer(player: Player, private val palette: PlaybackNotificationPalette) :
    ForwardingSimpleBasePlayer(player) {
    override fun getState(): State {
        val state = super.getState()
        if (state.timeline.isEmpty) return state
        val metadata = state.currentMetadata.buildUpon()
            .setArtworkUri(null)
            .setArtworkData(palette.encoded(), null)
            .build()
        return state.buildUpon().setPlaylist(state.timeline, state.currentTracks, metadata).build()
    }

    fun updatePalette(appearance: io.shenread.core.model.settings.AppAppearance? = null) {
        if (palette.update(appearance)) invalidateState()
    }
}
