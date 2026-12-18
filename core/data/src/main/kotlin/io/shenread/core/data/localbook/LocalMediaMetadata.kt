package io.shenread.core.data.localbook

import android.media.MediaMetadataRetriever
import java.io.File

internal data class LocalMediaMetadata(
    val title: String,
    val author: String,
    val video: Boolean,
    val durationMs: Long,
) {
    companion object {
        fun read(file: File, name: String): LocalMediaMetadata {
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(file.path)
                val video = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
                val audio = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
                require(video || audio) { "文件没有可读取的音视频轨道，请检查格式或文件是否损坏" }
                return LocalMediaMetadata(
                    reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf(String::isNotBlank)
                        ?: name.substringBeforeLast('.'),
                    reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(),
                    video,
                    reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                )
            } finally {
                reader.release()
            }
        }
    }
}
