// Standard Drive HTTP status codes.
@file:Suppress("MagicNumber")

package io.shenread.core.data.sync

import io.shenread.core.model.book.ProgressSyncProvider
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class GoogleDriveProgressApi @Inject constructor(private val http: CloudHttp) : CloudObjectApi {
    suspend fun identify(token: String): CloudCredentials {
        val target = (BASE + "about").toHttpUrl().newBuilder()
            .addQueryParameter("fields", "user(permissionId,emailAddress,displayName)").build()
        val user = JSONObject(http.execute(http.request(target, token).get().build()).text).getJSONObject("user")
        return CloudCredentials(
            ProgressSyncProvider.GOOGLE_DRIVE, "android-appdata", user.getString("permissionId"),
            user.optString("emailAddress", "Google Drive"), "appDataFolder", token, "",
            System.currentTimeMillis() + TOKEN_MS,
            user.getString("emailAddress"),
        )
    }
    override suspend fun list(
        account: CloudCredentials,
        bookKey: String,
        collection: CloudCollection,
    ): List<CloudObject> {
        val result = mutableListOf<CloudObject>()
        var page = ""
        do {
            val target = (BASE + "files").toHttpUrl().newBuilder().addQueryParameter("spaces", "appDataFolder")
                .addQueryParameter(
                    "q",
                    "trashed = false and 'appDataFolder' in parents and name contains '${collection.prefix(bookKey)}'",
                )
                .addQueryParameter("fields", "nextPageToken,files(id,name)").addQueryParameter("pageSize", "1000")
                .apply { if (page.isNotEmpty()) addQueryParameter("pageToken", page) }.build()
            val json = JSONObject(http.execute(http.request(target, account.accessToken).get().build()).text)
            val files = json.getJSONArray("files")
            for (index in 0 until files.length()) {
                val file = files.getJSONObject(index)
                result += CloudObject(file.getString("name"), file.getString("id"))
            }
            require(result.size <= MAX_OBJECTS) { "Google Drive 进度目录过大，请检查应用数据" }
            page = json.optString("nextPageToken")
        } while (page.isNotEmpty())
        return result
    }
    override suspend fun read(account: CloudCredentials, value: CloudObject, limit: Int): String {
        val target = (BASE + "files/" + value.id).toHttpUrl().newBuilder().addQueryParameter("alt", "media").build()
        return http.execute(
            http.request(target, account.accessToken).get().build(),
            limit = limit,
        ).text
    }
    override suspend fun create(
        account: CloudCredentials,
        bookKey: String,
        name: String,
        text: String,
        collection: CloudCollection,
    ) {
        val metadata = JSONObject().put("name", name).put("parents", org.json.JSONArray().put("appDataFolder"))
            .put("mimeType", "application/json")
        val body = MultipartBody.Builder().setType(
            "multipart/related".toMediaType(),
        ).addPart(http.json(metadata.toString()))
            .addPart(http.json(text)).build()
        val target = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id".toHttpUrl()
        http.execute(http.request(target, account.accessToken).post(body).build(), setOf(200, 201))
    }
    override suspend fun delete(account: CloudCredentials, value: CloudObject) {
        http.execute(
            http.request((BASE + "files/" + value.id).toHttpUrl(), account.accessToken).delete().build(),
            setOf(204, 404),
        )
    }
    private companion object {
        const val BASE = "https://www.googleapis.com/drive/v3/"
        const val MAX_OBJECTS = 20_000
        const val TOKEN_MS = 3_000_000L
    }
}
