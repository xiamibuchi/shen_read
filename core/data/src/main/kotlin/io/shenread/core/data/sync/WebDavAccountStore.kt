package io.shenread.core.data.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.book.ProgressSyncSettings
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

internal data class WebDavAccount(
    val settings: ProgressSyncSettings,
    val password: String,
    val deviceId: String,
    val cloud: CloudCredentials? = null,
) {
    val space: String get() = cloud?.space ?: syncHash(settings.endpoint + "\n" + settings.username)
}

internal fun syncHash(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/** Device-only encrypted credentials; neither Android backup nor a book archive includes this directory. */
@Singleton
class WebDavAccountStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val file get() = AtomicFile(File(context.noBackupFilesDir, "webdav-progress-account"))
    private val identity get() = AtomicFile(File(context.noBackupFilesDir, "progress-installation-id"))

    @Synchronized
    internal fun deviceId(): String = if (identity.baseFile.exists()) {
        identity.openRead().bufferedReader().use { it.readText() }
    } else {
        UUID.randomUUID().toString().also { write(identity, it.toByteArray(Charsets.UTF_8)) }
    }

    @Synchronized
    internal fun load(): WebDavAccount {
        val id = deviceId()
        if (!file.baseFile.exists()) {
            return WebDavAccount(
                ProgressSyncSettings(deviceName = android.os.Build.MODEL.take(ProgressWire.MAX_DEVICE_NAME)),
                "",
                id,
            )
        }
        val encrypted = file.openRead().use { input ->
            val bytes = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (bytes.size() <= MAX_BYTES) {
                val count = input.read(buffer)
                if (count < 0) break
                bytes.write(buffer, 0, count)
            }
            require(bytes.size() in IV_BYTES + 1..MAX_BYTES) { "WebDAV 账户文件无效，请重新配置" }
            bytes.toByteArray()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, encrypted.copyOfRange(0, IV_BYTES)))
        val json = JSONObject(String(cipher.doFinal(encrypted.copyOfRange(IV_BYTES, encrypted.size)), Charsets.UTF_8))
        val password = json.getString("password")
        return WebDavAccount(
            ProgressSyncSettings(
                endpoint = json.getString("endpoint"),
                username = json.getString("username"),
                deviceName = json.getString("deviceName"),
                enabled = json.getBoolean("enabled"),
                hasPassword = password.isNotEmpty(),
                allowLocalHttp = json.getBoolean("allowLocalHttp"),
            ),
            password,
            id,
        )
    }

    @Synchronized
    internal fun save(value: ProgressSyncSettings, password: String?): WebDavAccount {
        val previous = load()
        val url = value.endpoint.trim().toHttpUrl()
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
            "WebDAV 地址不能包含账号密码、查询参数或片段"
        }
        require(url.isHttps || (value.allowLocalHttp && isLocalHost(url.host))) { "请使用 HTTPS；局域网 HTTP 需要明确开启" }
        require(
            value.endpoint.length <= MAX_ENDPOINT && value.username.length <= MAX_USERNAME &&
                value.deviceName.length <= ProgressWire.MAX_DEVICE_NAME,
        ) {
            "WebDAV 配置过长"
        }
        val secret = password ?: previous.password
        require(secret.length <= MAX_SECRET) { "WebDAV 密码过长" }
        val normalized = value.copy(
            endpoint = url.toString().trimEnd('/') + "/",
            username = value.username.trim(),
            deviceName = value.deviceName.trim().ifBlank { "阅读设备" },
            hasPassword = secret.isNotEmpty(),
        )
        val json = JSONObject().put("endpoint", normalized.endpoint).put("username", normalized.username)
            .put("deviceName", normalized.deviceName).put("enabled", normalized.enabled)
            .put("allowLocalHttp", normalized.allowLocalHttp).put("password", secret)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        write(file, cipher.iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8)))
        return WebDavAccount(normalized, secret, previous.deviceId)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(
                        KeyProperties.BLOCK_MODE_GCM,
                    ).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
        }.generateKey()
    }

    private fun write(target: AtomicFile, bytes: ByteArray) {
        val output = target.startWrite()
        try {
            output.write(bytes)
            target.finishWrite(output)
        } catch (
            error: java.io.IOException,
        ) {
            target.failWrite(output)
            throw error
        }
    }

    @Suppress("MagicNumber") // IPv4 octet bounds and RFC 1918/loopback prefixes.
    private fun isLocalHost(host: String): Boolean {
        if (host == "localhost" || host == "::1") return true
        val parts = host.split('.').map { it.toIntOrNull() ?: return false }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        return parts[0] == 127 || parts[0] == 10 || (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 172 && parts[1] in 16..31)
    }

    private companion object {
        const val KEY_ALIAS = "shenread-webdav-progress-v1"
        const val IV_BYTES = 12
        const val MAX_BYTES = 16 * 1024
        const val TAG_BITS = 128
        const val MAX_ENDPOINT = 2048
        const val MAX_USERNAME = 512
        const val MAX_SECRET = 4096
    }
}
