package io.shenread.core.data.sync

import io.shenread.core.model.book.*
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProgressAccountStore @Inject constructor(
    private val webdav: WebDavAccountStore,
    private val cloud: CloudAccountVault,
    private val clients: CloudOAuthClients,
) {
    internal fun load(): WebDavAccount {
        val provider = cloud.selected()
        if (provider == ProgressSyncProvider.WEBDAV) return webdav.load()
        val credentials = cloud.load(provider)
        val preferences = cloud.preferences(provider)
        return WebDavAccount(
            ProgressSyncSettings(
                provider = provider,
                connected = credentials != null,
                accountLabel = credentials?.label.orEmpty(),
                accountFingerprint = credentials?.space.orEmpty(),
                authorizationConfigured = when (provider) {
                    ProgressSyncProvider.ONEDRIVE -> clients.microsoftClientId.isNotBlank()
                    ProgressSyncProvider.DROPBOX -> clients.dropboxAppKey.isNotBlank()
                    else -> true
                },
                enabled = credentials != null && preferences.optBoolean("enabled", false),
                deviceName = preferences.optString(
                    "deviceName",
                    android.os.Build.MODEL.take(ProgressWire.MAX_DEVICE_NAME),
                ),
            ),
            "",
            webdav.deviceId(),
            credentials,
        )
    }
    internal fun save(value: ProgressSyncSettings, password: String?): WebDavAccount {
        if (value.provider == ProgressSyncProvider.WEBDAV) {
            webdav.save(value, password)
        } else {
            require(!value.enabled || cloud.load(value.provider) != null) { "请先连接云盘账号" }
            require(value.deviceName.length <= ProgressWire.MAX_DEVICE_NAME) { "本机名称过长" }
            cloud.preferences(
                value.provider,
                JSONObject().put("enabled", value.enabled)
                    .put("deviceName", value.deviceName.trim().ifBlank { "阅读设备" }),
            )
        }
        cloud.select(value.provider)
        return load()
    }
    internal fun select(provider: ProgressSyncProvider): WebDavAccount {
        cloud.select(provider)
        return load()
    }
    internal fun disconnect(): WebDavAccount {
        val provider = cloud.selected()
        require(provider != ProgressSyncProvider.WEBDAV) { "WebDAV 请使用暂停同步" }
        cloud.disconnect(provider)
        return load()
    }
}
