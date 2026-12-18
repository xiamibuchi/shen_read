package io.shenread.core.domain.usecase

import io.shenread.core.model.book.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** Serializes foreground choices without coupling a repository to a screen or Activity. */
@Singleton
class BookIntakeCoordinator @Inject constructor() {
    private val lock = Mutex()
    private val sequence = AtomicLong()
    private val mutable = MutableStateFlow<BookIntakeRequest?>(null)
    val request = mutable.asStateFlow()
    private var answer: CompletableDeferred<BookIntakeChoice>? = null

    suspend fun choose(
        book: Book,
        candidates: List<WorkCandidate>,
        migrationTargets: Set<BookId> = emptySet(),
    ): BookIntakeChoice = lock.withLock {
        if (candidates.isEmpty()) return@withLock BookIntakeChoice(BookIntakeAction.COEXIST)
        val pending = CompletableDeferred<BookIntakeChoice>()
        val prompt = BookIntakeRequest(sequence.incrementAndGet(), book, candidates, migrationTargets)
        answer = pending
        mutable.value = prompt
        try {
            val selected = pending.await()
            if (selected.action == BookIntakeAction.SKIP || selected.action == BookIntakeAction.OPEN_EXISTING) {
                throw BookIntakeDismissed()
            }
            selected
        } finally {
            mutable.value = null
            answer = null
            pending.cancel()
        }
    }

    fun select(token: Long, choice: BookIntakeChoice): Boolean {
        val prompt = mutable.value?.takeIf { it.token == token } ?: return false
        val valid = when (choice.action) {
            BookIntakeAction.COEXIST -> (choice.target == null && choice.carry == BookCarryOptions()) ||
                prompt.candidates.any { it.book.id == choice.target }

            BookIntakeAction.SKIP -> choice.target == null

            BookIntakeAction.OPEN_EXISTING -> prompt.candidates.any { it.book.id == choice.target }

            BookIntakeAction.MIGRATE -> choice.target in prompt.migrationTargets && choice.carry == BookCarryOptions()
        }
        return valid && answer?.complete(choice) == true
    }
}

/** A user decision, not an import failure; callers already propagate cancellation. */
class BookIntakeDismissed : CancellationException("已保留本机图书")
