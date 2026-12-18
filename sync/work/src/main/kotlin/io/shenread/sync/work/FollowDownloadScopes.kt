package io.shenread.sync.work

import android.content.Context
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Persist large chapter selections outside WorkManager's 10 KB input limit, including retries/resumes. */
@Singleton
class FollowDownloadScopes @Inject constructor(@ApplicationContext context: Context) {
    private val directory = File(context.filesDir, "follow-download-scopes")
    data class Scope(val chapterKeys: Set<String>, val wifiOnly: Boolean)

    @Synchronized
    fun delete(id: UUID) {
        AtomicFile(File(directory, "$id.json")).delete()
    }

    @Synchronized
    fun read(id: UUID): Scope? {
        val file = AtomicFile(File(directory, "$id.json"))
        if (!file.baseFile.exists() && !File(directory, "$id.json.bak").exists()) return null
        val json = JSONObject(file.readFully().toString(Charsets.UTF_8))
        val keys = json.getJSONArray("chapters")
        return Scope((0 until keys.length()).map { keys.getString(it) }.toSet(), json.getBoolean("wifiOnly"))
    }

    @Synchronized
    fun save(id: UUID, scope: Scope) {
        check(directory.isDirectory || directory.mkdirs()) { "无法保存追更下载范围" }
        val file = AtomicFile(File(directory, "$id.json"))
        val stream = file.startWrite()
        try {
            val json = JSONObject().put("chapters", JSONArray(scope.chapterKeys.toList()))
                .put("wifiOnly", scope.wifiOnly)
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (error: java.io.IOException) {
            file.failWrite(stream)
            throw error
        }
    }
}
