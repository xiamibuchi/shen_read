package io.shenread.core.epub

import java.io.InputStream

/** InputStream.readNBytes is not available on Android 12, our minimum supported version. */
internal fun InputStream.readEpubPrefix(limit: Int): ByteArray {
    val bytes = ByteArray(limit)
    var used = 0
    while (used < limit) {
        var count = read(bytes, used, limit - used)
        if (count == 0) {
            val next = read()
            if (next >= 0) bytes[used] = next.toByte()
            count = if (next >= 0) 1 else -1
        }
        if (count < 0) break
        used += count
    }
    return if (used == limit) bytes else bytes.copyOf(used)
}
