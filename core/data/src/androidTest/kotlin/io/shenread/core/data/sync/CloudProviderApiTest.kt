@file:Suppress("MagicNumber")

package io.shenread.core.data.sync

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.book.ProgressSyncProvider
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Real HTTP request construction against deterministic responses; not a claim of live provider authorization. */
class CloudProviderApiTest {
    private fun credentials(provider: ProgressSyncProvider) = CloudCredentials(
        provider, "test-client", "test-account",
        "test", "test-root", "test-access", "test-refresh", Long.MAX_VALUE, "test@example.invalid",
    )
    private fun http(handler: (Request) -> Pair<Int, String>): CloudHttp = CloudHttp(
        OkHttpClient.Builder()
            .followRedirects(false).addInterceptor { chain ->
                val value = handler(chain.request())
                Response.Builder().request(
                    chain.request(),
                ).protocol(Protocol.HTTP_1_1).code(value.first).message("fixture")
                    .body(value.second.toResponseBody("application/json".toMediaType())).build()
            }.build(),
    )

    @Test fun googleUsesAppDataFolderPaginationAndRelatedMultipart() = runBlocking {
        val requests = mutableListOf<Request>()
        val api = GoogleDriveProgressApi(
            http { request ->
                requests += request
                when {
                    request.url.encodedPath.startsWith("/upload/") -> {
                        assertTrue(request.body!!.contentType().toString().startsWith("multipart/related"))
                        val buffer = okio.Buffer()
                        request.body!!.writeTo(buffer)
                        assertTrue(buffer.readUtf8().contains("appDataFolder"))
                        200 to "{\"id\":\"created\"}"
                    }

                    request.url.queryParameter("pageToken") == "next" ->
                        200 to
                            "{\"files\":[{\"id\":\"b\",\"name\":\"second\"}]}"

                    else -> 200 to "{\"nextPageToken\":\"next\",\"files\":[{\"id\":\"a\",\"name\":\"first\"}]}"
                }
            },
        )
        assertEquals(2, api.list(credentials(ProgressSyncProvider.GOOGLE_DRIVE), "a".repeat(64)).size)
        assertEquals("appDataFolder", requests.first().url.queryParameter("spaces"))
        assertTrue(requests.first().url.queryParameter("q")!!.contains("appDataFolder"))
        api.create(credentials(ProgressSyncProvider.GOOGLE_DRIVE), "key", "name.json", "{}")
    }

    @Test fun oneDriveCannotForwardBearerCredentialsToAForeignPaginationHost() = runBlocking {
        var count = 0
        val api = OneDriveProgressApi(
            http { request ->
                count++
                if (request.url.encodedPath.endsWith("/children")) {
                    200 to
                        "{\"value\":[],\"@odata.nextLink\":\"https://foreign.invalid/steal\"}"
                } else {
                    200 to "{\"id\":\"folder\",\"folder\":{}}"
                }
            },
        )
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { api.list(credentials(ProgressSyncProvider.ONEDRIVE), "a".repeat(64)) }
        }
        assertEquals(2, count)
    }

    @Test fun oneDriveSignedDownloadDoesNotForwardTheBearerToken() = runBlocking {
        val client = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val request = chain.request()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
            if (request.url.host == "graph.microsoft.com") {
                assertEquals("Bearer test-access", request.header("Authorization"))
                response.code(302).header("Location", "https://download.example.invalid/content?signed=fixture")
                    .body("".toResponseBody()).build()
            } else {
                assertEquals("download.example.invalid", request.url.host)
                assertNull(request.header("Authorization"))
                response.code(200).body("verified operation".toResponseBody()).build()
            }
        }.build()
        val api = OneDriveProgressApi(CloudHttp(client))
        assertEquals("verified operation", api.read(credentials(ProgressSyncProvider.ONEDRIVE), CloudObject("n", "id")))
    }

    @Test fun dropboxLostAcknowledgementChecksExactContentsInsteadOfRenamingAConflict() = runBlocking {
        var downloaded = false
        val api = DropboxProgressApi(
            http { request ->
                when {
                    request.url.encodedPath.endsWith("create_folder_v2") ->
                        409 to
                            "{\"error_summary\":\"path/conflict/folder/...\"}"

                    request.url.encodedPath.endsWith("upload") -> {
                        val args = JSONObject(request.header("Dropbox-API-Arg")!!)
                        assertFalse(args.getBoolean("autorename"))
                        assertTrue(args.getBoolean("strict_conflict"))
                        409 to "{\"error_summary\":\"path/conflict/file/...\"}"
                    }

                    else -> {
                        downloaded = true
                        200 to "same operation"
                    }
                }
            },
        )
        api.create(credentials(ProgressSyncProvider.DROPBOX), "book", "name.json", "same operation")
        assertTrue(downloaded)
    }

    @Test fun refreshRotatesEncryptedCredentialsAndAccountReplacementRejectsOldRequests() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "cloud-vault-" + UUID.randomUUID()).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir(): File = directory
        }
        try {
            val vault = CloudAccountVault(context)
            val old = credentials(ProgressSyncProvider.ONEDRIVE).copy(expiresAt = 0)
            vault.connect(old)
            val tokens = CloudTokens(
                context,
                vault,
                http { request ->
                    assertEquals("login.microsoftonline.com", request.url.host)
                    assertEquals("refresh_token", (request.body as FormBody).value(0))
                    200 to JSONObject().put("access_token", "rotated-access")
                        .put("refresh_token", "rotated-refresh").put("expires_in", 3600).toString()
                },
            )
            val fresh = tokens.valid(old)
            assertEquals("rotated-refresh", vault.load(old.provider)!!.refreshToken)
            assertEquals("rotated-access", fresh.accessToken)
            val stored = File(directory, "cloud-progress-accounts").readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(stored.contains("rotated-access"))
            assertFalse(stored.contains("rotated-refresh"))
            vault.connect(old.copy(accountId = "different-account"))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { tokens.valid(fresh) } }
            assertFalse(vault.preferences(old.provider).optBoolean("enabled"))
        } finally {
            directory.deleteRecursively()
        }
    }
}
