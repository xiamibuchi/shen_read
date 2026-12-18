package io.shenread.core.data.repository

import android.net.Uri
import androidx.media3.datasource.DataSpec
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.data.source.SourceMediaHttp
import io.shenread.core.model.book.LrcLyrics
import io.shenread.core.model.book.LrcParser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.URI
import javax.inject.Inject

/** Inline LRC or a bounded HTTP LRC document, using the media source's headers and TLS policy. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MediaLyricsRepository @Inject constructor(@IoDispatcher private val io: CoroutineDispatcher) {
    suspend fun load(value: String, baseUrl: String?, headers: Map<String, String>): LrcLyrics = withContext(io) {
        val inline = LrcParser.parse(value)
        if (inline.lines.isNotEmpty()) return@withContext inline
        val uri = runCatching { baseUrl?.let { URI(it).resolve(value.trim()) } ?: URI(value.trim()) }.getOrNull()
        require(uri?.scheme in setOf("http", "https") && uri?.host != null) { "没有可用的 LRC 时间轴" }
        val source = SourceMediaHttp.factory().createDataSource()
        val data = ByteArrayOutputStream()
        try {
            source.open(DataSpec.Builder().setUri(Uri.parse(uri.toString())).setHttpRequestHeaders(headers).build())
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = source.read(buffer, 0, buffer.size)
                if (read < 0) break
                require(data.size() + read <= LrcParser.MAX_CHARACTERS) { "歌词超过大小限制" }
                data.write(buffer, 0, read)
            }
        } finally {
            source.close()
        }
        LrcParser.parse(data.toString(Charsets.UTF_8.name())).also {
            require(it.lines.isNotEmpty()) { "没有可用的 LRC 时间轴" }
        }
    }
}
