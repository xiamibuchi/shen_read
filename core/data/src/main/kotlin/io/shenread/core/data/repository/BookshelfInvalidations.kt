package io.shenread.core.data.repository

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform

/** Query immediately on entry, then merge writes before querying (not merely before rendering). */
internal fun <T> Flow<T>.paceBookshelfQueries(): Flow<T> = conflate().transform {
    emit(it)
    // Continuous downloads still get a trailing refresh, at most once per second.
    delay(1_000)
}
