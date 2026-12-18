package io.shenread.core.data.source

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Shared TLS behavior for online playback and adaptive media downloads. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object SourceMediaHttp {
    private const val CONNECT_TIMEOUT_SECONDS = 20L
    private const val READ_TIMEOUT_SECONDS = 30L

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .apply { SourceTls.configure(this) }
            .build()
    }

    fun factory(): HttpDataSource.Factory = OkHttpDataSource.Factory(client)

    /** Radio TS streams may declare an empty H264 track which otherwise prevents audio track discovery. */
    fun mediaSource(data: DataSource.Factory, item: MediaItem, audioOnly: Boolean): MediaSource {
        val local = checkNotNull(item.localConfiguration)
        return if (audioOnly &&
            Util.inferContentTypeForUriAndMimeType(local.uri, local.mimeType) == C.CONTENT_TYPE_HLS
        ) {
            HlsMediaSource.Factory(data).setExtractorFactory(
                DefaultHlsExtractorFactory(DefaultTsPayloadReaderFactory.FLAG_IGNORE_H264_STREAM, true),
            ).createMediaSource(item)
        } else {
            DefaultMediaSourceFactory(data).createMediaSource(item)
        }
    }
}
