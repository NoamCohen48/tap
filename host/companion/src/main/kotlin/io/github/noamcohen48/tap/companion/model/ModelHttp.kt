package io.github.noamcohen48.tap.companion.model

import io.github.noamcohen48.tap.companion.TapLog
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Requests to one service, which the log calls [area]. [unreachable] is said when there is no connection. */
internal class ModelHttp(private val area: String, private val unreachable: String, seconds: Long = 45, setUp: OkHttpClient.Builder.() -> Unit = {}) {
    private val Request.label get() = "$method ${url.encodedPath}"
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(seconds, TimeUnit.SECONDS)
        .callTimeout(seconds + 45, TimeUnit.SECONDS)
        .apply(setUp)
        .build()

    suspend fun <T> request(request: Request, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    TapLog.fail(area, request.label, e)
                    continuation.resumeWithException(ProviderFailure(unreachable, e))
                }

                override fun onResponse(call: Call, response: Response) {
                    // Only a refusal's text: what is returned otherwise can hold credentials.
                    TapLog.add(area, "${request.label} HTTP ${response.code}" +
                        if (response.isSuccessful) "" else "\n" + runCatching { response.peekBody(1_000).string() }.getOrDefault(""))
                    try {
                        continuation.resume(response.use(read))
                    } catch (failure: Exception) {
                        continuation.resumeWithException(failure)
                    }
                }
            })
        }
}

internal fun ResponseBody.smallText(limit: Long = 131_072): String {
    val reader = source()
    check(!reader.request(limit + 1)) { "The server response exceeded the size limit." }
    return reader.readUtf8()
}
