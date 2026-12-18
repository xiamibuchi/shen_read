package io.shenread.core.contracts.source

import java.io.IOException

/** Only transient transport failures and explicitly retryable HTTP responses use this signal. */
class TransientNetworkException(message: String, val retryAfterMillis: Long? = null, cause: Throwable? = null) :
    IOException(message, cause)
