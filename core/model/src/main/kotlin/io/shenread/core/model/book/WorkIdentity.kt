package io.shenread.core.model.book

import java.text.Normalizer
import java.util.Locale

/** A search key only: it never establishes content/locator compatibility. */
data class WorkIdentity(val title: String, val author: String, val type: BookType) {
    fun match(other: WorkIdentity): WorkMatch? {
        if (type != other.type || title.isEmpty() || title != other.title) return null
        return when {
            author.isEmpty() || other.author.isEmpty() -> WorkMatch.POSSIBLE_TITLE
            author == other.author -> WorkMatch.SAME_WORK
            else -> null
        }
    }

    companion object {
        fun of(title: String, author: String, type: BookType): WorkIdentity =
            WorkIdentity(normalize(title), normalize(author), type)

        private fun normalize(value: String): String = buildString {
            var space = false
            Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).forEach { character ->
                if (character.isWhitespace() || Character.isSpaceChar(character)) {
                    space = isNotEmpty()
                } else {
                    if (space) append(' ')
                    append(character)
                    space = false
                }
            }
        }
    }
}

enum class WorkMatch { SAME_INSTANCE, SAME_WORK, POSSIBLE_TITLE }

data class WorkCandidate(val book: BookSummary, val match: WorkMatch)

fun Book.workIdentity(): WorkIdentity = WorkIdentity.of(name, author, type)

fun BookSummary.workIdentity(): WorkIdentity = WorkIdentity.of(name, author, type)

/** Includes retained history; stable identity takes precedence over metadata. */
fun Book.workCandidates(records: List<BookSummary>): List<WorkCandidate> = WorkCandidateIndex(records).candidates(this)

/** Batch previews normalize each local record once and inspect only the matching title/type bucket. */
class WorkCandidateIndex(records: List<BookSummary>) {
    private val byId = records.associateBy { it.id }
    private val byTitle = records.map { it to it.workIdentity() }.groupBy { it.second.title to it.second.type }

    fun candidates(book: Book): List<WorkCandidate> {
        val key = book.workIdentity()
        val matches = byTitle[key.title to key.type].orEmpty().mapNotNull { (record, identity) ->
            key.match(identity)?.let { WorkCandidate(record, it) }
        }.filterNot { it.book.id == book.id }
        val same = byId[book.id]?.let { listOf(WorkCandidate(it, WorkMatch.SAME_INSTANCE)) }.orEmpty()
        return (same + matches).sortedWith(compareBy({ it.match.ordinal }, { it.book.id.value }))
    }
}
