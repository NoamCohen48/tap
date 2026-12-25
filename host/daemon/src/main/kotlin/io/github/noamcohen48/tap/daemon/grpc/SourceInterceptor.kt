package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.InvalidProtocolBufferException
import io.github.noamcohen48.tap.api.v1.SourceLocation
import io.github.noamcohen48.tap.api.v1.SourceStack
import io.grpc.Context
import io.grpc.Contexts
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.Status

/** The lines of the caller's project that made the running call (its `tap-source-bin` header); null when it sent none. */
internal val SOURCE: Context.Key<List<SourceLocation>> = Context.key("tap-source")

/**
 * Makes a call's `tap-source-bin` header readable as [SOURCE] while the call runs, for the event log
 * ([LoggedEvent.getSourceList][io.github.noamcohen48.tap.api.v1.LoggedEvent.getSourceList]). The lines are only shown to people; nothing
 * opens a file by them. A header that is not a [SourceStack] is INVALID_ARGUMENT before anything runs.
 */
class SourceInterceptor : ServerInterceptor {
    override fun <ReqT, RespT> interceptCall(
        call: ServerCall<ReqT, RespT>,
        headers: Metadata,
        next: ServerCallHandler<ReqT, RespT>,
    ): ServerCall.Listener<ReqT> {
        val sent = headers.get(HEADER) ?: return next.startCall(call, headers)
        val frames =
            try {
                SourceStack.parseFrom(sent).framesList
            } catch (_: InvalidProtocolBufferException) {
                null
            }
        if (frames == null || frames.size > MAX_FRAMES || !frames.all(::valid)) {
            call.close(Status.INVALID_ARGUMENT.withDescription("tap-source-bin must be a SourceStack of at most $MAX_FRAMES frames"), Metadata())
            return object : ServerCall.Listener<ReqT>() {}
        }
        return Contexts.interceptCall(Context.current().withValue(SOURCE, frames), call, headers, next)
    }

    companion object {
        val HEADER: Metadata.Key<ByteArray> = Metadata.Key.of("tap-source-bin", Metadata.BINARY_BYTE_MARSHALLER)
        const val MAX_FRAMES = 8
        private const val MAX_CHARS = 1_024

        fun valid(frame: SourceLocation): Boolean = frame.file.length in 1..MAX_CHARS && frame.line >= 1 && frame.function.length <= MAX_CHARS
    }
}
