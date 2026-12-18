package io.shenread.core.comic

import java.security.MessageDigest

/** Archive revision is a content hash; replacing/reordering a scan never reuses an old index's rule. */
fun comicLocalPageIdentity(revision: String, index: Int): String = comicIdentity("archive", revision, index.toString())

/** URL identity is scoped by chapter, not image-list order. Changed source URLs conservatively reset exceptions. */
fun comicOnlinePageIdentity(chapter: String, image: String): String = comicIdentity("online", chapter, image)

private fun comicIdentity(vararg pieces: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    pieces.forEach {
        val bytes = it.toByteArray(Charsets.UTF_8)
        digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
        digest.update(':'.code.toByte())
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
