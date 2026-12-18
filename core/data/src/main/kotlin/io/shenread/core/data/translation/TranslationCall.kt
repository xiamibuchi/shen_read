package io.shenread.core.data.translation

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

internal suspend fun <T> Call.readTranslation(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, error: IOException) {
            continuation.resumeWithException(error)
        }

        @Suppress("TooGenericExceptionCaught")
        override fun onResponse(call: Call, response: Response) {
            val result = try {
                Result.success(response.use(read))
            } catch (error: Exception) {
                Result.failure(error)
            }
            continuation.resumeWith(result)
        }
    })
}
