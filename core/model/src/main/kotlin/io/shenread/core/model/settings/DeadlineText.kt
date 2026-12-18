package io.shenread.core.model.settings

/** Checks inside the regex VM, including catastrophic backtracking. */
class DeadlineText private constructor(private val value: CharSequence, private val deadline: Long) : CharSequence {
    constructor(value: String, timeoutMs: Long) : this(
        value as CharSequence,
        System.nanoTime() + timeoutMs.coerceIn(1, MAX_TIMEOUT_MS) * NANOS_PER_MILLISECOND,
    )

    private companion object {
        const val MAX_TIMEOUT_MS = 86_400_000L
        const val NANOS_PER_MILLISECOND = 1_000_000L
    }

    private fun checkDeadline() {
        if (System.nanoTime() - deadline >= 0) throw ReplacementTimeoutException()
    }
    override val length: Int get() = value.length
    override fun get(index: Int): Char {
        checkDeadline()
        return value[index]
    }
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
        DeadlineText(value.subSequence(startIndex, endIndex), deadline)
    override fun toString(): String {
        checkDeadline()
        return value.toString()
    }
}

class ReplacementTimeoutException : RuntimeException()
