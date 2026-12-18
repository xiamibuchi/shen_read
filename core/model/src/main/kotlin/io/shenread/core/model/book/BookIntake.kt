package io.shenread.core.model.book

enum class BookIntakeAction { COEXIST, MIGRATE, OPEN_EXISTING, SKIP }

typealias BookIntakeChooser = suspend (Book, List<WorkCandidate>, Set<BookId>) -> BookIntakeChoice

data class BookCarryOptions(
    val group: Boolean = false,
    val customCover: Boolean = false,
    val name: Boolean = false,
    val author: Boolean = false,
    val intro: Boolean = false,
    val tags: Boolean = false,
)

data class BookIntakeChoice(
    val action: BookIntakeAction,
    val target: BookId? = null,
    val carry: BookCarryOptions = BookCarryOptions(),
)

data class BookIntakeRequest(
    val token: Long,
    val book: Book,
    val candidates: List<WorkCandidate>,
    val migrationTargets: Set<BookId> = emptySet(),
)
