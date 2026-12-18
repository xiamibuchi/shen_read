package io.shenread.feature.source.subscription

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.google.gson.JsonArray
import io.shenread.core.data.source.ContentSourceCodec
import io.shenread.core.model.source.ContentSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal suspend fun shareSubscriptionRules(context: Context, sources: List<ContentSource>) {
    val file = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, "subscription-share").apply { mkdirs() }
        File(folder, "subscriptions-${UUID.randomUUID()}.json").apply {
            writeText(JsonArray().apply { sources.forEach { add(ContentSourceCodec.encode(it, true)) } }.toString())
        }
    }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".download-files", file)
    context.startActivity(
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("订阅规则", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            "分享订阅规则",
        ),
    )
}
