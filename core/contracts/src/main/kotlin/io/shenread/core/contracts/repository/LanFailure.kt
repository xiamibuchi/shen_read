package io.shenread.core.contracts.repository

/** Stable protocol failures; callers must not infer a category from translated messages. */
class LanFailure(val code: LanErrorCode, message: String) : IllegalStateException(message)

enum class LanErrorCode(val status: Int) {
    INVALID_REQUEST(400),
    VERSION_MISMATCH(409),
    PREVIEW_STALE(409),
    PROGRESS_CONFLICT(409),
    INSUFFICIENT_STORAGE(507),
    PAIRING_EXPIRED(410),
    PAIRING_PASSWORD_REQUIRED(401),
    PAIRING_LOCKED(429),
    LIMIT_EXCEEDED(413),
    RESOURCE_UNAVAILABLE(404),
    OPERATION_CONFLICT(409),
    INTERNAL_ERROR(500),
}
