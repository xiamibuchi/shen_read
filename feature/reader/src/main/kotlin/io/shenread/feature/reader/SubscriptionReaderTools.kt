package io.shenread.feature.reader

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.source.SubscriptionArticle
import io.shenread.feature.reader.aloud.ReadAloudService
import io.shenread.feature.reader.aloud.ReadAloudStateHolder
import io.shenread.feature.reader.media.BookMediaService

/** App supplies this slot to subscriptions; feature modules never depend on each other. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun SubscriptionReaderTools(article: SubscriptionArticle, vm: SubscriptionPlaybackViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    DisposableEffect(activity, article.id) {
        onDispose {
            if (activity != null && !activity.isChangingConfigurations && !activity.isInPictureInPictureMode) {
                BookMediaService.leavePlaybackPage("article:${article.id}")
            }
        }
    }
    val speech by ReadAloudStateHolder.state.collectAsStateWithLifecycle()
    val playback by BookMediaService.playback.collectAsStateWithLifecycle()
    val links by produceState<List<io.shenread.core.data.source.ContentMediaLink>>(
        emptyList(),
        article.id,
        article.content,
    ) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { vm.resources.media(article) }
    }
    var viewing by remember(article.id) { mutableStateOf(false) }
    val active = speech.bookId == "article:${article.id}"
    TextButton(onClick = {
        if (active && speech.isPlaying) {
            ReadAloudService.pause(context)
        } else if (active && speech.isPaused) {
            ReadAloudService.resume(context)
        } else {
            ReadAloudService.start(context, "article:${article.id}", 0, 0)
        }
    }) { Text(if (active && speech.isPlaying) "暂停朗读" else "朗读") }
    if (active) {
        TextButton(onClick = { ReadAloudService.stop(context) }) { Text("停止朗读") }
        speech.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    links.forEachIndexed { index, media ->
        TextButton(onClick = {
            BookMediaService.article(context, article.id, media.url, media.video)
            viewing = true
        }) { Text((if (media.video) "播放视频" else "播放音频") + if (links.size > 1) " ${index + 1}" else "") }
    }
    if (playback.bookId == "article:${article.id}") {
        TextButton(onClick = { viewing = true }) { Text("播放器") }
    }
    if (viewing) {
        SubscriptionMediaDialog(article, playback) {
            BookMediaService.leavePlaybackPage("article:${article.id}")
            viewing = false
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun SubscriptionMediaDialog(
    article: SubscriptionArticle,
    playback: io.shenread.feature.reader.media.BookPlayback,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    LifecycleStartEffect(article.id) {
        BookMediaService.returnToPlaybackPage("article:${article.id}")
        onStopOrDispose {}
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)) {
                Text(article.title, style = MaterialTheme.typography.titleMedium)
                playback.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                val player = playback.player?.takeIf { playback.bookId == "article:${article.id}" }
                if (playback.body?.video == true) {
                    AndroidView(factory = { androidx.media3.ui.PlayerView(it) }, update = {
                        it.player = player
                    }, onRelease = { it.player = null }, modifier = Modifier.fillMaxWidth().weight(1f))
                } else {
                    Column(
                        Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.SpaceEvenly,
                        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                    ) {
                        PlaybackListeningSummary(
                            title = article.title,
                            cover = { modifier ->
                                io.shenread.core.ui.component.BookCover(
                                    article.title,
                                    article.image,
                                    modifier,
                                    sourceUrl = article.sourceUrl,
                                    type = io.shenread.core.model.book.BookType.AUDIO,
                                )
                            },
                        )
                    }
                }
                MediaControls(player)
                FlowRow {
                    TextButton(onClick = { dismiss() }) { Text("返回文章") }
                    TextButton(onClick = {
                        playback.player?.pause()
                        dismiss()
                    }) { Text("暂停并返回") }
                    TextButton(onClick = {
                        context.stopService(android.content.Intent(context, BookMediaService::class.java))
                        dismiss()
                    }) { Text("停止播放") }
                }
            }
        }
    }
}
