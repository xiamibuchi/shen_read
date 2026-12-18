package io.shenread.core.data.sync

import io.shenread.core.model.book.ProgressEvent
import kotlinx.coroutines.CancellationException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CloudProgressTransport @Inject internal constructor(private val storage: CloudStorageTransport) {
    internal suspend fun read(account: WebDavAccount, key: String): List<RemoteProgressHead> =
        storage.authorized(account) { api, auth ->
            val objects = CloudProgressObjects.latest(key, api.list(auth, key))
            objects.map { value ->
                RemoteProgressHead(CloudProgressObjects.decode(key, value, api.read(auth, value)), null)
            }
        }
    internal suspend fun write(account: WebDavAccount, event: ProgressEvent, previous: RemoteProgressHead?) {
        CloudProgressObjects.checkPrevious(event, previous?.event)
        storage.authorized(account) { api, auth ->
            val name = CloudProgressObjects.name(event)
            val objects = api.list(auth, event.bookKey)
            val existing = objects.firstOrNull { it.name == name }
            if (existing != null) {
                require(CloudProgressObjects.decode(event.bookKey, existing, api.read(auth, existing)) == event) {
                    "云盘同名进度内容不一致"
                }
            } else {
                api.create(auth, event.bookKey, name, ProgressWire.encode(event))
            }
            // Relay preserves the original actor; prune only its dominated versions after a durable create.
            try {
                val after = api.list(auth, event.bookKey)
                val confirmed = after.firstOrNull { it.name == name }
                if (confirmed != null) {
                    require(CloudProgressObjects.decode(event.bookKey, confirmed, api.read(auth, confirmed)) == event)
                    CloudProgressObjects.obsolete(event.bookKey, event, after).forEach { api.delete(auth, it) }
                }
            } catch (
                error: CancellationException,
            ) {
                throw error
            } catch (
                _: IOException,
            ) { /* Upload is committed; cleanup can wait for a later reading action. */ }
        }
    }
}
