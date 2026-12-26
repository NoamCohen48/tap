package io.github.noamcohen48.tap.daemon.core

import kotlinx.coroutines.Job
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The job of the gRPC call that is running, for work inside it that runs in a shorter job of its
 * own (`withContext(Dispatchers.IO)`): what lasts as long as the call belongs to this one.
 */
internal class CallJob(
    val job: Job,
) : AbstractCoroutineContextElement(CallJob) {
    companion object Key : CoroutineContext.Key<CallJob>
}
