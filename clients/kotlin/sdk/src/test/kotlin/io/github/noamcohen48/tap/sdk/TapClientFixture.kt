package io.github.noamcohen48.tap.sdk

import io.grpc.ManagedChannel
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

/**
 * A [TapClient] on in-process grpc-kotlin fakes of the server's services. No real devices involved.
 */
abstract class TapClientFixture {
    internal lateinit var serverName: String
    internal lateinit var fakeConnections: FakeClientConnectionService
    internal lateinit var fakeDevices: FakeDeviceService
    internal lateinit var fakeApps: FakeAppService
    internal lateinit var fakeAppData: FakeAppPrivateDataService
    internal lateinit var fakeData: FakeDeviceDataService
    internal lateinit var fakeLogs: FakeDeviceLogService

    /** The `tap-step` header of every call the server got, by method name (`Execute`); null when it had none. */
    internal val steps = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()
    internal lateinit var grpcServer: io.grpc.Server
    internal lateinit var channel: ManagedChannel

    @BeforeEach
    fun start() {
        serverName = InProcessServerBuilder.generateName()
        fakeConnections = FakeClientConnectionService()
        fakeDevices = FakeDeviceService()
        fakeApps = FakeAppService()
        fakeAppData = FakeAppPrivateDataService()
        fakeData = FakeDeviceDataService()
        fakeLogs = FakeDeviceLogService()
        grpcServer =
            InProcessServerBuilder
                .forName(serverName)
                .directExecutor()
                .addService(fakeConnections)
                .addService(fakeDevices)
                .addService(fakeApps)
                .addService(fakeData)
                .addService(object : io.github.noamcohen48.tap.api.v1.AndroidSystemServiceGrpcKt.AndroidSystemServiceCoroutineImplBase() {
                    override suspend fun fragmentStack(
                        request: io.github.noamcohen48.tap.api.v1.FragmentStackRequest,
                    ): io.github.noamcohen48.tap.api.v1.FragmentStackResponse {
                        assertTrue(request.app.attachedDeviceId.isNotEmpty())
                        val component = io.github.noamcohen48.tap.api.v1.AndroidComponent.newBuilder()
                            .setPackageName(request.app.packageName).setClassName("test.app.Main")
                        val fragment = io.github.noamcohen48.tap.api.v1.AndroidFragment.newBuilder()
                            .setId("1").setClassName("HomeFragment").setAdded(true)
                        val manager = io.github.noamcohen48.tap.api.v1.AndroidFragmentManager.newBuilder().addFragments(fragment)
                            .addBackStack(io.github.noamcohen48.tap.api.v1.AndroidFragmentBackStackEntry.newBuilder().setName("home"))
                        return io.github.noamcohen48.tap.api.v1.FragmentStackResponse.newBuilder()
                            .addActivities(
                                io.github.noamcohen48.tap.api.v1.AndroidActivityFragments.newBuilder()
                                    .setComponent(component).setLoaded(true).setFragmentManager(manager),
                            )
                            .addActivities(io.github.noamcohen48.tap.api.v1.AndroidActivityFragments.newBuilder().setComponent(component))
                            .build()
                    }

                    override suspend fun startIntentActivity(
                        request: io.github.noamcohen48.tap.api.v1.StartIntentActivityRequest,
                    ): io.github.noamcohen48.tap.api.v1.StartIntentActivityResponse {
                        assertTrue(request.clientConnectionId.isNotEmpty())
                        assertTrue(request.attachedDeviceId.isNotEmpty())
                        assertEquals("content://fixture/item", request.intent.dataUri)
                        assertEquals("payload", request.intent.extrasList.single().stringValue)
                        return io.github.noamcohen48.tap.api.v1.StartIntentActivityResponse.newBuilder().setActivity(
                            io.github.noamcohen48.tap.api.v1.AndroidComponent.newBuilder()
                                .setPackageName("test.app").setClassName("test.app.Entry"),
                        ).build()
                    }

                    override suspend fun audioUsage(
                        request: io.github.noamcohen48.tap.api.v1.AudioUsageRequest,
                    ): io.github.noamcohen48.tap.api.v1.AudioUsageResponse {
                        assertEquals("test.app", request.app.packageName)
                        return io.github.noamcohen48.tap.api.v1.AudioUsageResponse.newBuilder()
                            .addFocus(io.github.noamcohen48.tap.api.v1.AndroidAudioFocus.newBuilder().setGain("GAIN")).build()
                    }

                    override suspend fun listLocationRequests(
                        request: io.github.noamcohen48.tap.api.v1.ListLocationRequestsRequest,
                    ): io.github.noamcohen48.tap.api.v1.ListLocationRequestsResponse =
                        io.github.noamcohen48.tap.api.v1.ListLocationRequestsResponse.newBuilder().addRequests(
                            io.github.noamcohen48.tap.api.v1.AndroidLocationRequest.newBuilder().setProvider("gps")
                                .setIntervalMs(0).setRequesterPackage(request.app.packageName),
                        ).build()
                })
                .addService(fakeAppData)
                .addService(fakeLogs)
                .intercept(
                    object : io.grpc.ServerInterceptor {
                        override fun <ReqT, RespT> interceptCall(
                            call: io.grpc.ServerCall<ReqT, RespT>,
                            headers: io.grpc.Metadata,
                            next: io.grpc.ServerCallHandler<ReqT, RespT>,
                        ): io.grpc.ServerCall.Listener<ReqT> {
                            val step =
                                headers.get(
                                    io.grpc.Metadata.Key
                                        .of("tap-step", io.grpc.Metadata.ASCII_STRING_MARSHALLER),
                                )
                            steps += call.methodDescriptor.bareMethodName.orEmpty() to step
                            return next.startCall(call, headers)
                        }
                    },
                ).build()
                .start()
        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()
    }

    @AfterEach
    fun stop() {
        channel.shutdownNow()
        grpcServer.shutdownNow()
    }

    internal fun client() = TapClient("inprocess:$serverName", channel)

    internal suspend fun withDevice(
        options: DeviceOptions = DeviceOptions(),
        block: suspend (Device) -> Unit,
    ) {
        val connection = client().connect("logs")
        try {
            tapScope {
                val device = connection.attachDevice("emulator-5554", options = options)
                try {
                    block(device)
                } finally {
                    device.detach()
                }
            }
        } finally {
            connection.close()
        }
    }

    /** Runs [body] with an attached device, then detaches it. */
    internal fun onDevice(body: suspend CoroutineScope.(Device) -> Unit) {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                try {
                    withTimeout(20_000) { tapScope { body(device) } }
                } finally {
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }
}
