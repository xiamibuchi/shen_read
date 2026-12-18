// Standard Graph HTTP status codes and the abbreviated account label length.
@file:Suppress("MagicNumber")

package io.shenread.core.data.sync

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class OneDriveProgressApi @Inject constructor(private val http: CloudHttp) : CloudObjectApi {
    suspend fun identify(token: String, clientId: String, refresh: String, expires: Long): CloudCredentials {
        val root = JSONObject(http.execute(http.request(url("me/drive/special/approot"), token).get().build()).text)
        val drive = root.getJSONObject("parentReference").getString("driveId")
        return CloudCredentials(
            io.shenread.core.model.book.ProgressSyncProvider.ONEDRIVE,
            clientId,
            drive,
            "OneDrive · " + drive.takeLast(8),
            root.getString("id"),
            token,
            refresh,
            expires,
        )
    }
    override suspend fun list(
        account: CloudCredentials,
        bookKey: String,
        collection: CloudCollection,
    ): List<CloudObject> {
        val folder = folder(account, collection.folder(bookKey), false) ?: return emptyList()
        val objects = mutableListOf<CloudObject>()
        var next: HttpUrl? = url("me/drive/items/$folder/children").newBuilder()
            .addQueryParameter("\$select", "id,name,file").addQueryParameter("\$top", "200").build()
        while (next != null) {
            val page = JSONObject(http.execute(http.request(next, account.accessToken).get().build()).text)
            val values = page.getJSONArray("value")
            for (index in 0 until values.length()) {
                val value = values.getJSONObject(index)
                if (value.has("file")) objects += CloudObject(value.getString("name"), value.getString("id"))
            }
            require(objects.size <= MAX_OBJECTS) { "OneDrive 进度目录过大，请检查同步目录" }
            next = page.optString("@odata.nextLink").takeIf { it.isNotBlank() }?.toHttpUrl()?.also {
                require(it.isHttps && it.host == "graph.microsoft.com" && it.encodedPath.startsWith("/v1.0/")) {
                    "OneDrive 分页地址无效"
                }
            }
        }
        return objects
    }
    override suspend fun read(account: CloudCredentials, value: CloudObject, limit: Int): String {
        val response = http.execute(
            http.request(url("me/drive/items/${value.id}/content"), account.accessToken)
                .get().build(),
            setOf(200, 302),
            limit,
        )
        if (response.code == 200) return response.text
        // Graph issues a preauthenticated HTTPS download URL. Never forward the bearer token.
        val download = requireNotNull(response.location).toHttpUrl()
        require(download.isHttps && download.username.isEmpty() && download.password.isEmpty()) { "OneDrive 下载地址无效" }
        return http.execute(Request.Builder().url(download).get().build(), limit = limit).text
    }
    override suspend fun create(
        account: CloudCredentials,
        bookKey: String,
        name: String,
        text: String,
        collection: CloudCollection,
    ) {
        val folder = requireNotNull(folder(account, collection.folder(bookKey), true))
        val target = url("me/drive/items/$folder:/$name:/content")
        http.execute(http.request(target, account.accessToken).put(http.json(text)).build(), setOf(200, 201))
    }
    override suspend fun delete(account: CloudCredentials, value: CloudObject) {
        http.execute(
            http.request(url("me/drive/items/${value.id}"), account.accessToken).delete().build(),
            setOf(204, 404),
        )
    }
    private suspend fun folder(account: CloudCredentials, key: String, create: Boolean): String? {
        val target = url("me/drive/items/${account.rootId}:/$key")
        val response = http.execute(http.request(target, account.accessToken).get().build(), setOf(200, 404))
        if (response.code == 200) return JSONObject(response.text).getString("id")
        if (!create) return null
        val body = JSONObject().put(
            "name",
            key,
        ).put("folder", JSONObject()).put("@microsoft.graph.conflictBehavior", "fail")
        val made = http.execute(
            http.request(url("me/drive/items/${account.rootId}/children"), account.accessToken)
                .post(http.json(body.toString())).build(),
            setOf(201, 409),
        )
        if (made.code == 201) return JSONObject(made.text).getString("id")
        val existing = http.execute(http.request(target, account.accessToken).get().build())
        val json = JSONObject(existing.text)
        if (!json.has("folder")) throw IOException("OneDrive 同步目录与普通文件重名")
        return json.getString("id")
    }
    private fun url(path: String): HttpUrl = ("https://graph.microsoft.com/v1.0/" + path).toHttpUrl()
    private companion object {
        const val MAX_OBJECTS = 20_000
    }
}
