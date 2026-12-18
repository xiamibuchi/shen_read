package io.shenread.core.common.flow

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform

/** Emits the first value promptly and retains the latest while busy; no ticker runs while idle. */
fun <T> Flow<T>.throttleLatest(intervalMillis: Long): Flow<T> {
    require(intervalMillis > 0)
    return conflate().transform { value ->
        emit(value)
        delay(intervalMillis)
    }
}
