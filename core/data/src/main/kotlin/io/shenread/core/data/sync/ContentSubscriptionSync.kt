// Standard WebDAV status codes and bounded protocol collections.
@file:Suppress("MagicNumber")

package io.shenread.core.data.sync

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.shenread.core.data.repository.ContentStateJournal
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ContentStateEntity
import io.shenread.core.database.entity.SubscriptionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

data class ContentSyncStatus(val enabled: Boolean = false, val message: String? = null)

/** Durable field journal + immutable per-device snapshots; shared authorization, separate collection. */
@Singleton
class ContentSubscriptionSync @Inject constructor(
    private val database: ShenReadDatabase,
    private val journal: ContentStateJournal,
    private val accounts: ProgressAccountStore,
    private val cloud: CloudStorageTransport,
    private val http: CloudHttp,
    private val offline: io.shenread.core.data.source.ContentOfflineAssets? = null,
) {
    private val lock = Mutex()
    private val gson = Gson()
    val changes = database.contentWorkspaceDao().observeVersion()
    val status = database.subscriptionDao().observe(KIND).map { values ->
        val row = values.firstOrNull()
        ContentSyncStatus(row?.enabled == true && row.payload == accounts.load().space, row?.error)
    }
    suspend fun configure(enabled: Boolean) = withContext(Dispatchers.IO) {
        if (enabled) requireAvailable(accounts.load())
        database.subscriptionDao().save(
            SubscriptionEntity(KIND, KIND, accounts.load().space, enabled = enabled, error = null),
        )
    }
    suspend fun destination(): String = withContext(Dispatchers.IO) {
        val account = accounts.load()
        if (available(account)) {
            account.settings.provider.title + " · " +
                account.settings.accountLabel.ifBlank { account.settings.username }
        } else {
            "请先在阅读进度同步中配置账号"
        }
    }

    @Suppress("TooGenericExceptionCaught") // Persist transport/provider failures while preserving cancellation.
    suspend fun exchange(manual: Boolean = false): String = try {
        exchangeLocked(manual)
    } catch (cancel: kotlinx.coroutines.CancellationException) {
        throw cancel
    } catch (failure: Exception) {
        withContext(Dispatchers.IO) {
            database.subscriptionDao().get(KIND, KIND)?.let {
                database.subscriptionDao().save(it.copy(error = failure.message ?: "订阅同步失败，稍后重试"))
            }
        }
        throw failure
    }
    private suspend fun exchangeLocked(manual: Boolean): String = lock.withLock {
        withContext(Dispatchers.IO) {
            val settings = database.subscriptionDao().get(KIND, KIND)
            if (!manual && settings?.enabled != true) return@withContext "订阅同步已暂停"
            val account = accounts.load()
            requireAvailable(account)
            if (!manual && settings?.payload != account.space) {
                settings?.let { database.subscriptionDao().save(it.copy(enabled = false, error = "同步账号已变化，请重新启用订阅同步")) }
                return@withContext "订阅同步已暂停"
            }
            journal.seed()
            val objects = list(account)
            val latest = objects.groupBy { parseName(it.name)?.first }.filterKeys { it != null }.values.map { values ->
                val counter = values.maxOf { requireNotNull(parseName(it.name)).second }
                val candidates = values.filter { parseName(it.name)?.second == counter }
                require(candidates.map { it.name }.distinct().size == 1) { "云端同设备订阅版本冲突" }
                candidates.first()
            }
            require(latest.size <= 64) { "订阅同步设备超过 64 个" }
            var count = 0
            for (file in latest) {
                val text = read(account, file)
                val root = JsonParser.parseString(text).asJsonObject
                require(root["version"].asInt == 1) { "订阅同步版本不支持" }
                val states = root["states"].asJsonArray.map { gson.fromJson(it, ContentStateEntity::class.java) }
                require(syncHash(gson.toJson(states)) == file.name.substringAfterLast('_').removeSuffix(".json")) {
                    "订阅同步摘要不匹配"
                }
                require(
                    states.size <= 100_000 && root["counter"].asLong == parseName(file.name)?.second &&
                        root["device"].asString == parseName(file.name)?.first,
                ) {
                    "订阅同步状态数量或版本无效"
                }
                require(accounts.load().space == account.space) { "同步账号已变化" }
                mergeStates(states)
                count += states.size
            }
            val states = database.contentWorkspaceDao().states().sortedWith(
                compareBy<ContentStateEntity> {
                    it.key
                }.thenBy { it.field },
            )
            val stateDigest = syncHash(gson.toJson(states))
            val own = objects.filter {
                parseName(it.name)?.first == account.deviceId
            }.maxByOrNull { parseName(it.name)!!.second }
            val sequence =
                database.subscriptionDao().get(account.space, "content-sync-sequence")?.payload?.toLongOrNull() ?: 0L
            val reuse = own?.takeIf { it.name.endsWith("_$stateDigest.json") }
            val counter = if (reuse !=
                null
            ) {
                parseName(reuse.name)!!.second
            } else {
                maxOf(sequence, own?.let { parseName(it.name)!!.second } ?: 0L) +
                    1
            }
            require(counter > 0) { "订阅同步版本已超出范围" }
            val text = gson.toJson(
                mapOf(
                    "version" to 1,
                    "counter" to counter,
                    "device" to account.deviceId,
                    "states" to states,
                ),
            )
            require(text.toByteArray().size <= MAX_BYTES) { "订阅同步超过 32 MiB，请先备份并整理文章" }
            val name =
                CloudCollection.CONTENT_FOLDER + "_" + account.deviceId + "_" + counter + "_" + stateDigest + ".json"
            database.subscriptionDao().save(
                SubscriptionEntity(account.space, "content-sync-sequence", counter.toString(), enabled = false),
            )
            require(accounts.load().space == account.space) { "同步账号已变化" }
            if (objects.none { it.name == name }) create(account, name, text)
            val confirmed = list(account).firstOrNull { it.name == name }
            require(confirmed != null && read(account, confirmed) == text) { "云端未确认订阅状态，本机变更已保留" }
            // Delete only this installation's confirmed old snapshots. Other devices remain untouched.
            objects.filter { parseName(it.name)?.first == account.deviceId && it.name != name }
                .sortedByDescending { parseName(it.name)?.second }.drop(1).forEach { delete(account, it) }
            database.subscriptionDao().get(KIND, KIND)?.let {
                database.subscriptionDao().save(
                    it.copy(error = "已同步 $count 项远端状态", checkedAt = System.currentTimeMillis()),
                )
            }
            "订阅同步完成，已合并 $count 项状态"
        }
    }
    private suspend fun mergeStates(states: List<ContentStateEntity>) {
        journal.merge(states)
        states.filter { it.key.startsWith("a:") && it.field == "deleted" && it.value == "true" }.forEach {
            val id = it.key.removePrefix("a:")
            if (database.subscriptionDao().article(id) == null) offline?.clear(id)
        }
    }
    private fun available(account: WebDavAccount) = account.cloud != null || account.settings.endpoint.isNotBlank()
    private fun requireAvailable(account: WebDavAccount) = require(available(account)) { "请先配置阅读进度同步账号" }
    private fun folder(account: WebDavAccount) =
        requireNotNull(account.settings.endpoint.toHttpUrl().resolve(CloudCollection.CONTENT_FOLDER + "/"))
    private fun request(account: WebDavAccount, name: String? = null): Request.Builder {
        val root = folder(account)
        require(root.isHttps || account.settings.allowLocalHttp) { "请使用 HTTPS 或允许局域网 HTTP" }
        return Request.Builder().url(if (name == null) root else requireNotNull(root.resolve(name)))
            .header("Authorization", Credentials.basic(account.settings.username, account.password, Charsets.UTF_8))
            .header("Cache-Control", "no-cache")
    }
    private suspend fun list(account: WebDavAccount): List<CloudObject> {
        val values = if (account.cloud !=
            null
        ) {
            cloud.authorized(account) { api, auth -> api.list(auth, "", CloudCollection.CONTENT) }
        } else {
            val response = http.execute(
                request(account).header("Depth", "1").method("PROPFIND", null).build(),
                setOf(207, 404),
                MAX_BYTES,
            )
            if (response.code == 404) return emptyList()
            require(!response.text.contains("<!")) { "无效 WebDAV XML" }
            val parser = android.util.Xml.newPullParser().apply { setInput(response.text.reader()) }
            val result = mutableListOf<CloudObject>()
            while (parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG &&
                    parser.name.substringAfter(':') == "href"
                ) {
                    val url = folder(account).resolve(parser.nextText())
                    val name = url?.pathSegments?.lastOrNull().orEmpty()
                    if (parseName(name) != null &&
                        url == folder(account).resolve(name)
                    ) {
                        result += CloudObject(name, name)
                    }
                    require(result.size <= 20_000) { "订阅同步文件过多" }
                }
                parser.next()
            }
            result
        }
        return values.filter { parseName(it.name) != null }
    }
    private suspend fun read(account: WebDavAccount, file: CloudObject): String = if (account.cloud != null) {
        cloud.authorized(account) { api, auth -> api.read(auth, file, MAX_BYTES) }
    } else {
        http.execute(request(account, file.name).get().build(), limit = MAX_BYTES).text
    }
    private suspend fun create(account: WebDavAccount, name: String, text: String) {
        if (account.cloud !=
            null
        ) {
            cloud.authorized(account) { api, auth -> api.create(auth, "", name, text, CloudCollection.CONTENT) }
        } else {
            http.execute(request(account).method("MKCOL", null).build(), setOf(201, 405))
            http.execute(
                request(account, name).header("If-None-Match", "*").put(http.json(text)).build(),
                setOf(200, 201, 204, 412),
            )
        }
    }
    private suspend fun delete(account: WebDavAccount, file: CloudObject) {
        if (account.cloud != null) {
            cloud.authorized(account) { api, auth -> api.delete(auth, file) }
        } else {
            http.execute(request(account, file.name).delete().build(), setOf(200, 204, 404))
        }
    }
    private fun parseName(name: String): Pair<String, Long>? {
        val match = PATTERN.matchEntire(name) ?: return null
        return match.groupValues[1] to (match.groupValues[2].toLongOrNull() ?: return null)
    }
    private companion object {
        const val KIND = "content-sync"
        const val MAX_BYTES = 32 * 1024 * 1024
        val PATTERN = Regex(CloudCollection.CONTENT_FOLDER + "_([a-f0-9-]{36})_([0-9]{1,19})_([a-f0-9]{64})[.]json")
    }
}
