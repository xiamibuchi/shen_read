@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import io.shenread.core.model.book.ProgressSyncProvider
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Provider-shaped responses; the production account, transport, pagination and journal code all run. */
internal class ContentCloudFixture(val provider: ProgressSyncProvider) {
    val files = linkedMapOf<String, String>()
    val methods = mutableListOf<String>()
    var offline = false
    var loseReceipt = false
    var rejectToken = false
    var corruptReads = false
    var refreshes = 0
    var uploads = 0
    var pages = 0
    private var folderExists = false

    fun client(): OkHttpClient = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
        val request = chain.request()
        if (offline) throw IOException("mock cloud offline")
        methods += request.method + " " + request.url.encodedPath
        val token = request.url.encodedPath.endsWith("/token")
        val result = if (token) {
            refreshes++
            200 to JSONObject().put("access_token", "mock-rotated").put("refresh_token", "mock-refresh-rotated")
                .put("expires_in", 3600).toString()
        } else {
            check(request.header("Authorization")?.startsWith("Bearer mock-") == true)
            if (rejectToken && request.header("Authorization") != "Bearer mock-rotated") {
                401 to "{}"
            } else {
                when (provider) {
                    ProgressSyncProvider.ONEDRIVE -> oneDrive(request)
                    ProgressSyncProvider.GOOGLE_DRIVE -> google(request)
                    ProgressSyncProvider.DROPBOX -> dropbox(request)
                    else -> error("Use the WebDAV fixture")
                }
            }
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(result.first).message("mock")
            .body(result.second.toResponseBody()).build()
    }.build()

    private fun Request.text(): String = okio.Buffer().also { body!!.writeTo(it) }.readUtf8()
    private fun Request.json() = JSONObject(text())
    private fun read(name: String) = if (corruptReads) "{}" else files.getValue(name)
    private fun store(name: String, text: String): Pair<Int, String> {
        files[name] = text
        uploads++
        if (loseReceipt) {
            loseReceipt = false
            throw IOException("mock cloud lost upload receipt")
        }
        return 200 to "{\"id\":\"$name\"}"
    }

    private fun page(request: Request, key: String): List<String> {
        val offset = request.url.queryParameter(key)?.toIntOrNull() ?: 0
        return files.keys.drop(offset).take(1)
    }
    private fun oneDrive(request: Request): Pair<Int, String> {
        val path = request.url.pathSegments
        val last = path.last()
        if (request.method == "PUT") {
            check(request.url.encodedPath.contains("/folder:/shenread-content-state-v1_"))
            return store(path[path.lastIndex - 1].removeSuffix(":"), request.text())
        }
        if (request.method == "DELETE") {
            files.remove(last)
            return 204 to ""
        }
        if (last == "children" && request.method == "POST") {
            check(request.json().getString("name") == "shenread-content-state-v1")
            folderExists = true
            return 201 to "{\"id\":\"folder\",\"folder\":{}}"
        }
        if (last == "children") {
            pages++
            val offset = request.url.queryParameter("page")?.toIntOrNull() ?: 0
            val root = JSONObject().put(
                "value",
                JSONArray().apply {
                    page(request, "page").forEach {
                        put(JSONObject().put("id", it).put("name", it).put("file", JSONObject()))
                    }
                },
            )
            if (offset + 1 < files.size) {
                root.put(
                    "@odata.nextLink",
                    "https://graph.microsoft.com/v1.0/me/drive/items/folder/children?page=${offset + 1}",
                )
            }
            return 200 to root.toString()
        }
        if (last == "content") return 200 to read(path[path.lastIndex - 1])
        check(last == "shenread-content-state-v1")
        return if (folderExists) 200 to "{\"id\":\"folder\",\"folder\":{}}" else 404 to "{}"
    }
    private fun google(request: Request): Pair<Int, String> {
        if (request.url.encodedPath.startsWith("/upload/")) {
            val body = request.body as MultipartBody
            val parts = body.parts.map { part -> okio.Buffer().also { part.body.writeTo(it) }.readUtf8() }
            val metadata = JSONObject(parts[0])
            check(metadata.getJSONArray("parents").getString(0) == "appDataFolder")
            return store(metadata.getString("name"), parts[1])
        }
        if (request.method == "DELETE") {
            files.remove(request.url.pathSegments.last())
            return 204 to ""
        }
        if (request.url.queryParameter("alt") == "media") return 200 to read(request.url.pathSegments.last())
        check(request.url.queryParameter("spaces") == "appDataFolder")
        check(request.url.queryParameter("q")!!.contains("shenread-content-state-v1_"))
        pages++
        val offset = request.url.queryParameter("pageToken")?.toIntOrNull() ?: 0
        val root = JSONObject().put(
            "files",
            JSONArray().apply {
                page(request, "pageToken").forEach { put(JSONObject().put("id", it).put("name", it)) }
            },
        )
        if (offset + 1 < files.size) root.put("nextPageToken", (offset + 1).toString())
        return 200 to root.toString()
    }
    private fun dropbox(request: Request): Pair<Int, String> {
        val endpoint = request.url.encodedPath
        return when {
            endpoint.endsWith("/upload") -> dropboxUpload(request)

            endpoint.endsWith("/download") -> {
                val name = JSONObject(request.header("Dropbox-API-Arg")!!).getString("path").substringAfterLast('/')
                200 to read(name)
            }

            else -> dropboxMetadata(request)
        }
    }
    private fun dropboxUpload(request: Request): Pair<Int, String> {
        val arguments = JSONObject(request.header("Dropbox-API-Arg")!!)
        check(!arguments.getBoolean("autorename") && arguments.getBoolean("strict_conflict"))
        val name = arguments.getString("path").substringAfterLast('/')
        if (name in files) return 409 to "{}"
        return store(name, request.text())
    }
    private fun dropboxMetadata(request: Request): Pair<Int, String> {
        val endpoint = request.url.encodedPath
        val body = request.json()
        if (endpoint.endsWith("/delete_v2")) {
            files.remove(body.getString("path").substringAfterLast('/'))
            return 200 to "{}"
        }
        if (endpoint.endsWith("/create_folder_v2")) {
            check(body.getString("path") == "/shenread-content-state-v1")
            folderExists = true
            return 200 to "{}"
        }
        check(endpoint.endsWith("/list_folder") || endpoint.endsWith("/continue"))
        if (!folderExists) return 409 to "{\"error_summary\":\"path/not_found/mock\"}"
        pages++
        val offset = body.optString("cursor").toIntOrNull() ?: 0
        val entries = JSONArray().apply {
            files.keys.drop(offset).take(1).forEach {
                val item = JSONObject().put(".tag", "file").put("name", it)
                    .put("path_lower", "/shenread-content-state-v1/$it")
                put(item)
            }
        }
        return 200 to JSONObject().put("entries", entries).put("has_more", offset + 1 < files.size)
            .put("cursor", (offset + 1).toString()).toString()
    }
}
