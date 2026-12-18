package io.shenread.core.data.sync

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.book.ProgressSyncProvider
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

internal data class CloudCredentials(
    val provider: ProgressSyncProvider,
    val clientId: String,
    val accountId: String,
    val label: String,
    val rootId: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val googleEmail: String = "",
) {
    val space: String get() = syncHash(listOf(provider.name, clientId, accountId, rootId).joinToString("\n"))
}

@Singleton
class CloudAccountVault @Inject constructor(@ApplicationContext context: Context) {
    private val file = EncryptedSyncFile(context)

    @Synchronized internal fun selected(): ProgressSyncProvider =
        ProgressSyncProvider.valueOf(file.read().optString("selected", ProgressSyncProvider.WEBDAV.name))

    @Synchronized internal fun select(provider: ProgressSyncProvider) = mutate { it.put("selected", provider.name) }

    @Synchronized internal fun load(provider: ProgressSyncProvider): CloudCredentials? {
        val json = file.read().optJSONObject(provider.name) ?: return null
        return CloudCredentials(
            provider, json.getString("clientId"), json.getString("accountId"),
            json.getString("label"), json.getString("rootId"), json.getString("accessToken"),
            json.getString("refreshToken"), json.getLong("expiresAt"), json.optString("googleEmail"),
        )
    }

    @Synchronized internal fun connect(value: CloudCredentials) = mutate { root ->
        if (root.optJSONObject(value.provider.name)?.optString("accountId") != value.accountId) {
            root.put("preferences-" + value.provider.name, JSONObject().put("enabled", false))
        }
        root.put(value.provider.name, encode(value))
        root.put("selected", value.provider.name)
    }

    @Synchronized internal fun refresh(expected: CloudCredentials, value: CloudCredentials) {
        val current = load(expected.provider)
        require(
            current?.accountId == expected.accountId && current.clientId == expected.clientId &&
                current.rootId == expected.rootId,
        ) {
            "云同步账号已变化，请重新同步"
        }
        mutate { it.put(value.provider.name, encode(value)) }
    }

    @Synchronized internal fun preferences(provider: ProgressSyncProvider): JSONObject =
        file.read().optJSONObject("preferences-" + provider.name) ?: JSONObject()

    @Synchronized internal fun preferences(provider: ProgressSyncProvider, json: JSONObject) = mutate {
        it.put("preferences-" + provider.name, json)
    }

    @Synchronized internal fun disconnect(provider: ProgressSyncProvider) = mutate { root ->
        root.remove(provider.name)
        root.remove("preferences-" + provider.name)
    }

    @Synchronized internal fun pending(): JSONObject? = file.read().optJSONObject("pendingOAuth")

    @Synchronized internal fun pending(value: JSONObject?) = mutate {
        if (value == null) it.remove("pendingOAuth") else it.put("pendingOAuth", value)
    }
    private fun mutate(action: (JSONObject) -> Unit) {
        file.write(file.read().also(action))
    }
    private fun encode(value: CloudCredentials) = JSONObject().put("clientId", value.clientId)
        .put("accountId", value.accountId).put("label", value.label).put("rootId", value.rootId)
        .put("accessToken", value.accessToken).put("refreshToken", value.refreshToken)
        .put("expiresAt", value.expiresAt).put("googleEmail", value.googleEmail)
}
