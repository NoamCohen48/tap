package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.AppServiceGrpcKt
import io.grpc.Status
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

internal class FakeAppService : AppServiceGrpcKt.AppServiceCoroutineImplBase() {
    val requests = java.util.concurrent.CopyOnWriteArrayList<Any>()
    val installChunks = java.util.concurrent.CopyOnWriteArrayList<Int>()
    val installed = java.io.ByteArrayOutputStream()

    override suspend fun isRunning(
        request: io.github.noamcohen48.tap.api.v1.IsRunningRequest,
    ): io.github.noamcohen48.tap.api.v1.IsRunningResponse =
        io.github.noamcohen48.tap.api.v1.IsRunningResponse
            .newBuilder()
            .setRunning(true)
            .build()
            .also { requests += request }

    override suspend fun install(
        requests: kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.InstallRequest>,
    ): io.github.noamcohen48.tap.api.v1.InstallResponse {
        requests.collect { part ->
            if (part.hasHeader()) {
                this.requests += part.header
            } else {
                installChunks += part.chunk.size()
                synchronized(installed) { part.chunk.writeTo(installed) }
            }
        }
        return io.github.noamcohen48.tap.api.v1.InstallResponse
            .getDefaultInstance()
    }

    override suspend fun grantPermission(
        request: io.github.noamcohen48.tap.api.v1.GrantPermissionRequest,
    ): io.github.noamcohen48.tap.api.v1.GrantPermissionResponse {
        requests += request
        if (request.permission == "android.permission.NOPE") {
            throw io.grpc.StatusException(
                io.grpc.Status.FAILED_PRECONDITION
                    .withDescription("not granted after pm grant"),
            )
        }
        return io.github.noamcohen48.tap.api.v1.GrantPermissionResponse
            .getDefaultInstance()
    }

    override suspend fun revokePermission(
        request: io.github.noamcohen48.tap.api.v1.RevokePermissionRequest,
    ): io.github.noamcohen48.tap.api.v1.RevokePermissionResponse {
        requests += request
        return io.github.noamcohen48.tap.api.v1.RevokePermissionResponse
            .getDefaultInstance()
    }

    override suspend fun isPermissionGranted(
        request: io.github.noamcohen48.tap.api.v1.IsPermissionGrantedRequest,
    ): io.github.noamcohen48.tap.api.v1.IsPermissionGrantedResponse {
        requests += request
        return io.github.noamcohen48.tap.api.v1.IsPermissionGrantedResponse
            .newBuilder()
            .setGranted(request.permission == "android.permission.CAMERA")
            .build()
    }

    override suspend fun setLocales(
        request: io.github.noamcohen48.tap.api.v1.SetLocalesRequest,
    ): io.github.noamcohen48.tap.api.v1.SetLocalesResponse {
        requests += request
        return io.github.noamcohen48.tap.api.v1.SetLocalesResponse
            .getDefaultInstance()
    }

    override suspend fun getLocales(
        request: io.github.noamcohen48.tap.api.v1.GetLocalesRequest,
    ): io.github.noamcohen48.tap.api.v1.GetLocalesResponse {
        requests += request
        return io.github.noamcohen48.tap.api.v1.GetLocalesResponse
            .newBuilder()
            .addAllLocales(listOf("fr-FR", "en"))
            .build()
    }

    override suspend fun launch(
        request: io.github.noamcohen48.tap.api.v1.LaunchRequest,
    ): io.github.noamcohen48.tap.api.v1.LaunchResponse {
        requests += request
        return io.github.noamcohen48.tap.api.v1.LaunchResponse
            .getDefaultInstance()
    }

    override suspend fun foreground(
        request: io.github.noamcohen48.tap.api.v1.ForegroundRequest,
    ): io.github.noamcohen48.tap.api.v1.ForegroundResponse {
        requests += request
        return io.github.noamcohen48.tap.api.v1.ForegroundResponse
            .getDefaultInstance()
    }

    override suspend fun openLink(
        request: io.github.noamcohen48.tap.api.v1.OpenLinkRequest,
    ): io.github.noamcohen48.tap.api.v1.OpenLinkResponse {
        requests += request
        return io.github.noamcohen48.tap.api.v1.OpenLinkResponse
            .newBuilder()
            .apply { if (!request.anyApp) setActivity("com.test/.Orders") }
            .build()
    }

    override suspend fun coldLaunch(
        request: io.github.noamcohen48.tap.api.v1.ColdLaunchRequest,
    ): io.github.noamcohen48.tap.api.v1.ColdLaunchResponse {
        requests += request
        return io.github.noamcohen48.tap.api.v1.ColdLaunchResponse
            .newBuilder()
            .setProcess(
                io.github.noamcohen48.tap.api.v1.ProcessIdentity
                    .newBuilder()
                    .setPid(4242)
                    .setStartToken("token"),
            ).build()
    }
}
