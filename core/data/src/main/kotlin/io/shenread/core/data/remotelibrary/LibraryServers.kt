@file:Suppress("MagicNumber") // WebDAV status codes, binary signatures and bounded transport/crypto sizes.

package io.shenread.core.data.remotelibrary

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.data.sync.WebDavAccountStore
import io.shenread.core.model.book.LibraryServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

internal data class LibraryConnection(
    val server: LibraryServer,
    val root: String,
    val username: String,
    val password: String,
)

/** Library accounts are independent of sync enablement. Only the account reference is reused. */
@Singleton
class LibraryServers @Inject constructor(@ApplicationContext context: Context, private val sync: WebDavAccountStore) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "library-accounts.enc"))
    private val mutable = MutableStateFlow<List<LibraryServer>>(emptyList())
    val servers = mutable.asStateFlow()

    init {
        refresh()
    }

    @Synchronized
    fun refresh() {
        mutable.value = read().map { decode(it).first }
    }

    @Synchronized
    fun save(server: LibraryServer, password: String?) {
        require(server.id.matches(Regex("[a-zA-Z0-9_-]{1,80}"))) { "服务器标识无效" }
        require(server.name.isNotBlank()) { "请填写书库名称" }
        require(server.name.length <= 200) { "书库名称过长" }
        val rows = read().toMutableList()
        val previous = rows.find { it.optString("id") == server.id }
        val secret = password ?: previous?.optString("password").orEmpty()
        require(secret.length <= 4096) { "密码过长" }
        val normalized = if (server.reuseSync) {
            require(!server.rootPath.startsWith('/') && server.rootPath.split('/').none { it == ".." }) {
                "书库目录请填写相对于同步目录的路径"
            }
            server.copy(endpoint = "", username = "", hasPassword = false)
        } else {
            val root = normalizeRoot(server.endpoint)
            require(root.startsWith("https:") || server.allowHttp) { "HTTP 连接需要明确开启" }
            server.copy(endpoint = root, username = server.username.trim(), hasPassword = secret.isNotEmpty())
        }
        // Validate the current reference now; enabling progress synchronization is not required.
        connection(normalized, if (server.reuseSync) "" else secret)
        rows.removeAll { it.optString("id") == server.id }
        rows += JSONObject().put("id", normalized.id).put("name", normalized.name)
            .put("endpoint", normalized.endpoint).put("username", normalized.username)
            .put("password", if (normalized.reuseSync) "" else secret).put("reuseSync", normalized.reuseSync)
            .put("rootPath", normalized.rootPath.trim('/')).put("allowHttp", normalized.allowHttp)
            .put("allowInvalidCertificate", normalized.allowInvalidCertificate)
            .put("syncIdentity", if (normalized.reuseSync) syncIdentity() else "")
        write(rows)
        refresh()
    }

    @Synchronized
    fun delete(id: String) {
        write(read().filterNot { it.optString("id") == id })
        refresh()
    }

    @Synchronized
    internal fun connection(id: String): LibraryConnection {
        val row = read().find { it.optString("id") == id } ?: error("书库服务器已移除，请重新配置")
        val (server, password) = decode(row)
        if (server.reuseSync) {
            require(row.optString("syncIdentity") == syncIdentity()) {
                "阅读同步账号或地址已变化，请编辑此书库并保存确认关联"
            }
        }
        return connection(server, password)
    }

    private fun syncIdentity(): String {
        val account = sync.load()
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest((account.settings.endpoint + "\n" + account.settings.username).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun connection(server: LibraryServer, password: String): LibraryConnection {
        if (!server.reuseSync) {
            return LibraryConnection(
                server,
                normalizeRoot(server.endpoint),
                server.username,
                password,
            )
        }
        val account = sync.load()
        require(account.settings.endpoint.isNotBlank()) { "请先在阅读同步中保存 WebDAV 账号" }
        val base = normalizeRoot(account.settings.endpoint).toHttpUrl()
        val root = base.newBuilder().apply {
            server.rootPath.trim('/').split('/').filter { it.isNotEmpty() }.forEach(::addPathSegment)
            if (server.rootPath.isNotBlank()) addPathSegment("")
        }.build()
        require(root.isHttps || server.allowHttp || account.settings.allowLocalHttp) { "HTTP 连接需要明确开启" }
        return LibraryConnection(server, root.toString(), account.settings.username, account.password)
    }

    private fun decode(row: JSONObject): Pair<LibraryServer, String> {
        val password = row.optString("password")
        return LibraryServer(
            row.getString("id"), row.getString("name"), row.optString("endpoint"), row.optString("username"),
            password.isNotEmpty(), row.optBoolean("reuseSync"), row.optString("rootPath"),
            row.optBoolean("allowHttp"), row.optBoolean("allowInvalidCertificate"),
        ) to password
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(
                        KeyProperties.BLOCK_MODE_GCM,
                    ).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
        }.generateKey()
    }

    private fun read(): List<JSONObject> {
        if (!file.baseFile.exists()) return emptyList()
        val bytes = file.readFully()
        require(bytes.size in 13..(1024 * 1024)) { "书库账号文件无效" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val rows = JSONArray(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
        return (0 until rows.length()).map { rows.getJSONObject(it) }
    }

    private fun write(rows: List<JSONObject>) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(JSONArray(rows).toString().toByteArray(Charsets.UTF_8))
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: java.io.IOException) {
            file.failWrite(output)
            throw error
        }
    }

    companion object {
        private const val KEY = "shenread-library-accounts-v1"
        internal fun normalizeRoot(value: String): String {
            val url = value.trim().toHttpUrl()
            require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
                "书库地址不能包含账号密码、查询参数或片段"
            }
            return if (url.encodedPath.endsWith(
                    '/',
                )
            ) {
                url.toString()
            } else {
                url.newBuilder().addPathSegment("").build().toString()
            }
        }
    }
}
