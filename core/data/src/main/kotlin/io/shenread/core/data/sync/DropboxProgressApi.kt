// Standard Dropbox HTTP status codes.
@file:Suppress("MagicNumber")

package io.shenread.core.data.sync

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class DropboxProgressApi @Inject constructor(private val http: CloudHttp) : CloudObjectApi {
    override suspend fun list(
        account: CloudCredentials,
        bookKey: String,
        collection: CloudCollection,
    ): List<CloudObject> {
        val result = mutableListOf<CloudObject>()
        var body = JSONObject().put("path", folder(bookKey, collection)).put("recursive", false).put("limit", 2000)
        var endpoint = "files/list_folder"
        do {
            val response = http.execute(
                http.request((BASE + endpoint).toHttpUrl(), account.accessToken)
                    .post(http.json(body.toString())).build(),
                setOf(200, 409),
            )
            val json = JSONObject(response.text)
            if (response.code == 409) {
                if (json.optString("error_summary").startsWith("path/not_found/")) return emptyList()
                throw CloudHttpException(409)
            }
            val files = json.getJSONArray("entries")
            for (index in 0 until files.length()) {
                val file = files.getJSONObject(index)
                if (file.optString(".tag") ==
                    "file"
                ) {
                    result += CloudObject(file.getString("name"), file.getString("path_lower"))
                }
            }
            require(result.size <= MAX_OBJECTS) { "Dropbox 进度目录过大，请检查同步目录" }
            val more = json.getBoolean("has_more")
            if (!more) break
            endpoint = "files/list_folder/continue"
            body = JSONObject().put("cursor", json.getString("cursor"))
        } while (true)
        return result
    }
    override suspend fun read(account: CloudCredentials, value: CloudObject, limit: Int): String = http.execute(
        http.request("https://content.dropboxapi.com/2/files/download".toHttpUrl(), account.accessToken)
            .header("Dropbox-API-Arg", JSONObject().put("path", value.id).toString())
            .post(ByteArray(0).toRequestBody()).build(),
        limit = limit,
    ).text
    override suspend fun create(
        account: CloudCredentials,
        bookKey: String,
        name: String,
        text: String,
        collection: CloudCollection,
    ) {
        val folder = folder(bookKey, collection)
        if (collection == CloudCollection.PROGRESS) mkdir(account, "/shenread-progress-v1")
        mkdir(account, folder)
        val argument = JSONObject().put("path", folder + "/" + name).put("mode", "add")
            .put("autorename", false).put("strict_conflict", true).put("mute", true)
        val response = http.execute(
            http.request("https://content.dropboxapi.com/2/files/upload".toHttpUrl(), account.accessToken)
                .header("Dropbox-API-Arg", argument.toString())
                .post(text.toRequestBody("application/octet-stream".toMediaType())).build(),
            setOf(200, 409),
        )
        if (response.code == 409) {
            val existing = read(account, CloudObject(name, folder + "/" + name), text.toByteArray(Charsets.UTF_8).size)
            require(existing == text) { "Dropbox 已有同名但内容不同的进度，已保留本机待传记录" }
        }
    }
    override suspend fun delete(account: CloudCredentials, value: CloudObject) {
        val response = http.execute(
            http.request((BASE + "files/delete_v2").toHttpUrl(), account.accessToken)
                .post(http.json(JSONObject().put("path", value.id).toString())).build(),
            setOf(200, 409),
        )
        if (response.code == 409 &&
            !JSONObject(response.text).optString("error_summary").startsWith("path_lookup/not_found/")
        ) {
            throw CloudHttpException(409)
        }
    }
    private suspend fun mkdir(account: CloudCredentials, path: String) {
        val response = http.execute(
            http.request((BASE + "files/create_folder_v2").toHttpUrl(), account.accessToken)
                .post(http.json(JSONObject().put("path", path).put("autorename", false).toString())).build(),
            setOf(200, 409),
        )
        if (response.code == 409 &&
            !JSONObject(response.text).optString("error_summary").startsWith("path/conflict/folder/")
        ) {
            throw CloudHttpException(409)
        }
    }
    private fun folder(bookKey: String, collection: CloudCollection) = if (collection != CloudCollection.PROGRESS) {
        "/" + collection.folder(bookKey)
    } else {
        "/shenread-progress-v1/$bookKey"
    }
    private companion object {
        const val BASE = "https://api.dropboxapi.com/2/"
        const val MAX_OBJECTS = 20_000
    }
}
