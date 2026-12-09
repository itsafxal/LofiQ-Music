package com.lofiq.core.common

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

/**
 * Suspends until [Call] completes and aborts the underlying HTTP socket immediately
 * when the awaiting coroutine is cancelled (e.g. rapid skips, timeouts, or winning parallel races).
 */
suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        runCatching { cancel() }
    }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) {
                cont.resume(response) { _, _, _ ->
                    runCatching { response.close() }
                }
            } else {
                runCatching { response.close() }
            }
        }

        override fun onFailure(call: Call, e: IOException) {
            if (cont.isCancelled) return
            if (cont.isActive) {
                cont.resumeWithException(e)
            }
        }
    })
}
