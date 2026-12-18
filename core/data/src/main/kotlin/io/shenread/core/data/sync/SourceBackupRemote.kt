// HTTP/WebDAV status codes and bounded wire sizes.
@file:Suppress("MagicNumber")

package io.shenread.core.data.sync

import android.util.Xml
import io.shenread.core.data.repository.SourceBackupFormat
import io.shenread.core.model.book.ProgressSyncProvider
import io.shenread.core.model.source.RemoteSourceBackup
import io.shenread.core.model.source.SourceBackupDestination
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SourceBackupRemote @Inject constructor(
    private val accounts: ProgressAccountStore,
    private val cloud: CloudStorageTransport,
    private val http: CloudHttp,
) {
    internal fun destination(): SourceBackupDestination {
        val account = accounts.load()
        val settings = account.settings
        return SourceBackupDestination(
            account.space,
            settings.provider.title + " · " +
                if (settings.provider == ProgressSyncProvider.WEBDAV) settings.username else settings.accountLabel,
            if (settings.provider ==
                ProgressSyncProvider.WEBDAV
            ) {
                settings.endpoint.isNotBlank()
            } else {
                account.cloud != null
            },
        )
    }
    internal suspend fun list(space: String): List<RemoteSourceBackup> {
        val account = account(space)
        val files = if (account.cloud != null) {
            cloud.authorized(account) { api, auth -> api.list(auth, "", CloudCollection.SOURCES) }
        } else {
            webdavList(account)
        }
        return files.mapNotNull { value ->
            val matched = pattern.matchEntire(value.name) ?: return@mapNotNull null
            val time = matched.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            RemoteSourceBackup(value.name, value.id, space, time)
        }.distinctBy { it.name }.sortedWith(compareByDescending<RemoteSourceBackup> { it.createdAt }.thenBy { it.name })
    }
    internal suspend fun read(file: RemoteSourceBackup): String {
        val account = account(file.space)
        require(pattern.matches(file.name)) { "云端书源备份名称无效" }
        val value = CloudObject(file.name, file.objectId)
        val text = if (account.cloud != null) {
            // Bind reads to a fresh listing in the intended collection, not a caller-supplied object ID.
            cloud.authorized(account) { api, auth ->
                val listed = api.list(auth, "", CloudCollection.SOURCES).firstOrNull { it == value }
                require(listed != null) { "云端备份已变化，请刷新列表" }
                api.read(auth, listed, SourceBackupFormat.MAX_BYTES)
            }
        } else {
            require(value.id == value.name) { "WebDAV 备份地址无效" }
            http.execute(
                request(account, requireNotNull(folder(account).resolve(value.name))).get().build(),
                limit = SourceBackupFormat.MAX_BYTES,
            ).text
        }
        require(name(text) == file.name) { "云端书源备份摘要或标识不匹配" }
        return text
    }
    internal suspend fun upload(space: String, text: String) {
        val account = account(space)
        val name = name(text)
        val existing = list(space).firstOrNull { it.name == name }
        if (existing != null) {
            require(read(existing) == text) { "云端同名书源备份内容不同" }
            return
        }
        if (account.cloud != null) {
            cloud.authorized(account) { api, auth -> api.create(auth, "", name, text, CloudCollection.SOURCES) }
        } else {
            val folder = folder(account)
            http.execute(request(account, folder).method("MKCOL", null).build(), setOf(201, 405))
            val response = http.execute(
                request(account, requireNotNull(folder.resolve(name)))
                    .header("If-None-Match", "*").put(http.json(text)).build(),
                setOf(200, 201, 204, 412),
            )
            if (response.code == 412) {
                val file = RemoteSourceBackup(name, name, space, SourceBackupFormat.decode(text).createdAt)
                require(read(file) == text) { "云端同名书源备份内容不同" }
            }
        }
        val confirmed = list(space).firstOrNull { it.name == name }
        require(confirmed != null && read(confirmed) == text) { "云端尚未确认书源备份，请稍后重试；本地副本已保留" }
    }
    private fun account(space: String): WebDavAccount = accounts.load().also {
        require(it.space == space && destination().available) { "云盘账号或服务已变化，请刷新后重试" }
    }
    private fun name(text: String): String {
        val value = SourceBackupFormat.decode(text)
        return CloudCollection.SOURCE_FOLDER + "_" + value.createdAt + "_" + value.id + "_" + syncHash(text) + ".lgsb"
    }
    private fun folder(account: WebDavAccount): HttpUrl =
        requireNotNull(account.settings.endpoint.toHttpUrl().resolve(CloudCollection.SOURCE_FOLDER + "/"))
    private fun request(account: WebDavAccount, url: HttpUrl): Request.Builder {
        require(url.isHttps || account.settings.allowLocalHttp) { "WebDAV 需要 HTTPS 或明确允许局域网 HTTP" }
        return Request.Builder().url(url).header(
            "Authorization",
            Credentials.basic(account.settings.username, account.password, Charsets.UTF_8),
        ).header("Cache-Control", "no-cache")
    }
    private suspend fun webdavList(account: WebDavAccount): List<CloudObject> {
        val collection = folder(account)
        val response = http.execute(
            request(account, collection).header("Depth", "1").method("PROPFIND", null).build(),
            setOf(207, 404),
            LIST_LIMIT,
        )
        if (response.code == 404) return emptyList()
        val xml = response.text
        require(!xml.contains("<!", ignoreCase = true)) { "WebDAV 返回了不安全的 XML" }
        val parser = Xml.newPullParser().apply { setInput(xml.reader()) }
        val names = mutableSetOf<String>()
        var responseDepth = -1
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name.substringAfter(':') == "response") {
                responseDepth = parser.depth
            } else if (parser.eventType == XmlPullParser.START_TAG && parser.depth == responseDepth + 1 &&
                parser.name.substringAfter(':') == "href"
            ) {
                val url = collection.resolve(parser.nextText())
                val name = url?.pathSegments?.lastOrNull().orEmpty()
                if (pattern.matches(name) && url == collection.resolve(name)) names += name
                require(names.size <= MAX_OBJECTS) { "云端书源备份过多，请先在云盘整理" }
            }
            parser.next()
        }
        return names.map { CloudObject(it, it) }
    }
    private companion object {
        const val LIST_LIMIT = 8 * 1024 * 1024
        const val MAX_OBJECTS = 20_000
        val pattern = Regex(
            CloudCollection.SOURCE_FOLDER +
                "_([0-9]{1,19})_([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})_([a-f0-9]{64})[.]lgsb",
        )
    }
}
