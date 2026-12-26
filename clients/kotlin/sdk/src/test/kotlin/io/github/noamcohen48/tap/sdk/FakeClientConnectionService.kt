package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.ClientConnectionServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.ConnectRequest
import io.github.noamcohen48.tap.api.v1.ConnectResponse
import io.github.noamcohen48.tap.api.v1.DisconnectRequest
import io.github.noamcohen48.tap.api.v1.DisconnectResponse
import io.github.noamcohen48.tap.api.v1.Heartbeat
import io.github.noamcohen48.tap.api.v1.InfoRequest
import io.github.noamcohen48.tap.api.v1.InfoResponse
import io.github.noamcohen48.tap.api.v1.ObserveRequest
import io.github.noamcohen48.tap.api.v1.ObserveResponse
import io.github.noamcohen48.tap.api.v1.Observing
import io.grpc.Status
import io.grpc.StatusRuntimeException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal class FakeClientConnectionService : ClientConnectionServiceGrpcKt.ClientConnectionServiceCoroutineImplBase() {
    enum class ObserveMode {
        HELLO_THEN_PARK,
        EMPTY,
        ERROR_BEFORE_FIRST,
        HELLO_THEN_ERROR,
        HELLO_THEN_COMPLETE,
        STUBBORN,
    }

    val observes = AtomicInteger(0)
    val closes = AtomicInteger(0)
    val closeIds = CopyOnWriteArrayList<String>()
    val order = CopyOnWriteArrayList<String>()
    var observeMode: ObserveMode = ObserveMode.HELLO_THEN_PARK
    var observeError: Throwable = StatusRuntimeException(Status.UNAVAILABLE.withDescription("attach boom"))
    var closeError: Throwable? = null
    var closeEntered = CompletableDeferred<Unit>()
    var closeRelease: CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { it.complete(Unit) }
    val parkCompletions = CompletableDeferred<Unit>()

    @Volatile var parkError: Throwable? = null

    fun finishParkedObserve() {
        parkCompletions.complete(Unit)
    }

    override suspend fun connect(request: ConnectRequest): ConnectResponse =
        ConnectResponse.newBuilder().setClientConnectionId("conn-1").build()

    override fun observe(request: ObserveRequest): Flow<ObserveResponse> =
        flow {
            observes.incrementAndGet()
            when (observeMode) {
                ObserveMode.EMPTY -> {
                    // Complete without emitting: connect must fail and close the id.
                }

                ObserveMode.ERROR_BEFORE_FIRST -> {
                    throw observeError
                }

                ObserveMode.HELLO_THEN_PARK -> {
                    emit(
                        ObserveResponse
                            .newBuilder()
                            .setObserving(
                                Observing.newBuilder().setClientConnectionId(request.clientConnectionId),
                            ).build(),
                    )
                    try {
                        while (!parkCompletions.isCompleted) {
                            delay(10)
                        }
                        parkError?.let { throw it }
                        emit(ObserveResponse.newBuilder().setHeartbeat(Heartbeat.getDefaultInstance()).build())
                    } finally {
                        order.add("observe-cancelled")
                    }
                }

                ObserveMode.HELLO_THEN_ERROR -> {
                    emit(
                        ObserveResponse
                            .newBuilder()
                            .setObserving(
                                Observing.newBuilder().setClientConnectionId(request.clientConnectionId),
                            ).build(),
                    )
                    try {
                        delay(20)
                        throw observeError
                    } finally {
                        order.add("observe-cancelled")
                    }
                }

                ObserveMode.HELLO_THEN_COMPLETE -> {
                    emit(
                        ObserveResponse
                            .newBuilder()
                            .setObserving(
                                Observing.newBuilder().setClientConnectionId(request.clientConnectionId),
                            ).build(),
                    )
                    try {
                        delay(20)
                    } finally {
                        order.add("observe-cancelled")
                    }
                }

                ObserveMode.STUBBORN -> {
                    emit(
                        ObserveResponse
                            .newBuilder()
                            .setObserving(
                                Observing.newBuilder().setClientConnectionId(request.clientConnectionId),
                            ).build(),
                    )
                    try {
                        awaitCancellation()
                    } finally {
                        // Ignore cancellation for 10 s: the client's bounded teardown must win.
                        withContext(NonCancellable) { delay(10_000) }
                        order.add("observe-cancelled")
                    }
                }
            }
        }

    @Volatile var cleanupIssues: Map<String, String> = emptyMap()

    override suspend fun disconnect(request: DisconnectRequest): DisconnectResponse {
        closes.incrementAndGet()
        closeIds.add(request.clientConnectionId)
        if (!closeEntered.isCompleted) closeEntered.complete(Unit)
        withTimeout(30_000) { closeRelease.await() }
        closeError?.let { throw it }
        order.add("disconnect")
        return DisconnectResponse.newBuilder().putAllCleanupIssues(cleanupIssues).build()
    }

    override suspend fun info(request: InfoRequest): InfoResponse =
        InfoResponse.newBuilder().setApiCompatibility(io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY).build()
}
