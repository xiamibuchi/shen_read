package io.shenread.core.contracts.repository

import io.shenread.core.model.book.ProgressEvent
import io.shenread.core.model.book.ReadingLocator

/** Authenticated owner IDs are supplied by the LAN service, never trusted from request JSON. */
interface WebProgressRepository {
    suspend fun open(owner: String, deviceName: String, bookId: String, sessionId: String): WebProgressState
    suspend fun state(owner: String, bookId: String, sessionId: String): WebProgressState
    suspend fun submit(owner: String, bookId: String, request: WebProgressUpdate): WebProgressState
    suspend fun choose(owner: String, bookId: String, request: WebProgressChoice): WebProgressState
}

data class WebProgressUpdate(
    val sessionId: String,
    val requestId: String,
    val sequence: Long,
    val chapter: Int,
    val offset: Long,
    val revision: String,
)

/** A choice is conditional on the exact candidate set and phone position displayed to the user. */
data class WebProgressChoice(
    val sessionId: String,
    val requestId: String,
    val sequence: Long,
    val eventId: String,
    val expectedHeads: Set<String>,
    val expectedPosition: ReadingLocator?,
)

data class WebProgressState(
    val sessionId: String,
    val sequence: Long,
    val status: String,
    val current: ReadingLocator?,
    val choices: List<ProgressEvent>,
    val history: List<ProgressEvent>,
    val saved: ReadingLocator? = null,
    val message: String = "",
)
