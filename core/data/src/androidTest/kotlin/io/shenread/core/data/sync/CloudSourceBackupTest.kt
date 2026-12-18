@file:Suppress("MagicNumber")

package io.shenread.core.data.sync

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.shenread.core.data.repository.SourceBackupFormat
import io.shenread.core.model.book.CloudOAuthClients
import io.shenread.core.model.book.ProgressSyncProvider
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Exercises the real adapters with HTTP fixtures, without claiming live provider authorization. */
class CloudSourceBackupTest {
    @Test fun everyCloudProviderUsesAnIndependentCollectionAndRetriesTheSameLargeSnapshotIdempotently() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "source-cloud-" + UUID.randomUUID()).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir() = directory
        }
        try {
            for (provider in ProgressSyncProvider.entries.filter { it != ProgressSyncProvider.WEBDAV }) {
                val fixture = StorageFixture(provider)
                val http = CloudHttp(fixture.client())
                val vault = CloudAccountVault(context)
                vault.connect(
                    CloudCredentials(
                        provider, "fixture-client", provider.name, "fixture", "root",
                        "fixture-access", "fixture-refresh", Long.MAX_VALUE, "fixture@example.invalid",
                    ),
                )
                val accounts =
                    ProgressAccountStore(
                        WebDavAccountStore(context),
                        vault,
                        CloudOAuthClients("fixture-client", "fixture-client"),
                    )
                val remote = SourceBackupRemote(
                    accounts,
                    CloudStorageTransport(
                        CloudTokens(context, vault, http),
                        OneDriveProgressApi(http),
                        GoogleDriveProgressApi(http),
                        DropboxProgressApi(http),
                    ),
                    http,
                )
                val nodes = JsonArray().apply {
                    add(
                        JsonObject().apply {
                            addProperty("bookSourceUrl", "https://fixture.invalid")
                            addProperty("bookSourceName", "规则")
                            addProperty("enabled", false)
                            addProperty("customScript", "retained;".repeat(20_000))
                        },
                    )
                }
                val text = SourceBackupFormat.encode(SourceBackupFormat.create(nodes))
                assertTrue(text.toByteArray().size > ProgressWire.MAX_BYTES)
                val destination = remote.destination()
                assertThrows(java.io.IOException::class.java) {
                    runBlocking { remote.upload(destination.space, text) }
                }
                remote.upload(destination.space, text)
                val files = remote.list(destination.space)
                assertEquals(1, files.size)
                assertEquals(text, remote.read(files.single()))
                assertEquals(1, fixture.uploads)
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { remote.list("another-account-space") }
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }
    private class StorageFixture(private val provider: ProgressSyncProvider) {
        private val files = linkedMapOf<String, String>()
        private var loseAcknowledgement = true
        var uploads = 0
        fun client(): OkHttpClient = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer fixture-access", request.header("Authorization"))
            val before = uploads
            val payload = when (provider) {
                ProgressSyncProvider.GOOGLE_DRIVE -> google(request)
                ProgressSyncProvider.DROPBOX -> dropbox(request)
                else -> onedrive(request)
            }
            if (uploads > before && loseAcknowledgement) {
                loseAcknowledgement = false
                throw java.io.IOException("fixture lost acknowledgement")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(payload.toResponseBody()).build()
        }.build()
        private fun body(request: Request): String = okio.Buffer().let {
            request.body!!.writeTo(it)
            it.readUtf8()
        }
        private fun google(request: Request): String = when {
            request.url.encodedPath.startsWith("/upload/") -> {
                val parts = body(request).lineSequence().filter { it.startsWith("{") }.toList()
                val metadata = JSONObject(parts.first())
                assertEquals("appDataFolder", metadata.getJSONArray("parents").getString(0))
                files[metadata.getString("name")] = parts[1]
                uploads++
                "{}"
            }

            request.url.queryParameter("alt") == "media" -> files.getValue(request.url.pathSegments.last())

            else -> {
                assertTrue(request.url.queryParameter("q")!!.contains(CloudCollection.SOURCE_FOLDER + "_"))
                JSONObject().put(
                    "files",
                    JSONArray(
                        files.keys.map {
                            JSONObject().put("name", it).put("id", it)
                        },
                    ),
                ).toString()
            }
        }
        private fun onedrive(request: Request): String = when {
            request.method == "PUT" -> {
                assertTrue(request.url.encodedPath.contains("folder:/"))
                val name = request.url.encodedPath.substringAfter("folder:/").substringBefore(":/content")
                files[name] = body(request)
                uploads++
                "{}"
            }

            request.url.encodedPath.endsWith("/children") -> JSONObject().put(
                "value",
                JSONArray(
                    files.keys.map {
                        JSONObject().put("name", it).put("id", it).put("file", JSONObject())
                    },
                ),
            ).toString()

            request.url.encodedPath.endsWith("/content") -> files.getValue(request.url.pathSegments.dropLast(1).last())

            else -> {
                assertTrue(request.url.encodedPath.endsWith(":/" + CloudCollection.SOURCE_FOLDER))
                "{\"id\":\"folder\",\"folder\":{}}"
            }
        }
        private fun dropbox(request: Request): String = when {
            request.url.encodedPath.endsWith("create_folder_v2") -> {
                assertEquals("/" + CloudCollection.SOURCE_FOLDER, JSONObject(body(request)).getString("path"))
                "{}"
            }

            request.url.encodedPath.endsWith("upload") -> {
                val path = JSONObject(request.header("Dropbox-API-Arg")!!).getString("path")
                assertTrue(path.startsWith("/" + CloudCollection.SOURCE_FOLDER + "/"))
                files[path.substringAfterLast('/')] = body(request)
                uploads++
                "{}"
            }

            request.url.encodedPath.endsWith(
                "download",
            ) -> files.getValue(
                JSONObject(request.header("Dropbox-API-Arg")!!).getString("path").substringAfterLast('/'),
            )

            else -> {
                assertEquals("/" + CloudCollection.SOURCE_FOLDER, JSONObject(body(request)).getString("path"))
                JSONObject().put("has_more", false).put(
                    "entries",
                    JSONArray(
                        files.keys.map {
                            JSONObject().put(".tag", "file").put("name", it).put(
                                "path_lower",
                                "/" + CloudCollection.SOURCE_FOLDER + "/" + it,
                            )
                        },
                    ),
                ).toString()
            }
        }
    }
}
