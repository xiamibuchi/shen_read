package io.shenread.core.data.source

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

data class ContentMediaRequest(val articleId: String, val url: String, val video: Boolean)

/** App host dispatches article media to the shared player without a feature-to-feature dependency. */
@Singleton
class ContentMediaRequests @Inject constructor() {
    private val pending = Channel<ContentMediaRequest>(Channel.BUFFERED)
    val requests = pending.receiveAsFlow()
    fun open(id: String, url: String, video: Boolean): Boolean {
        if (url.toHttpUrlOrNull() == null) return false
        return pending.trySend(ContentMediaRequest(id, url, video)).isSuccess
    }
}
