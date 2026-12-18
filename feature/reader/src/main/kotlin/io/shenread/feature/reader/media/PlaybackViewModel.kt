package io.shenread.feature.reader.media

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.data.repository.PlaybackCoordinator
import io.shenread.core.model.book.PlaybackCommand
import io.shenread.core.model.book.PlaybackKind
import javax.inject.Inject

@HiltViewModel
class PlaybackViewModel @Inject constructor(private val coordinator: PlaybackCoordinator) : ViewModel() {
    val session = coordinator.state
    val media = coordinator.media
    fun command(kind: PlaybackKind, id: String?, command: PlaybackCommand) = coordinator.command(kind, id, command)
    fun mediaCommand(id: String?, command: PlaybackCommand) = command(PlaybackKind.MEDIA, id, command)
}
