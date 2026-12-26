package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.AttachedDeviceEntry as AttachedDeviceEntryProto
import io.github.noamcohen48.tap.api.v1.ClientConnectionServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.ConnectRequest
import io.github.noamcohen48.tap.api.v1.ConnectResponse
import io.github.noamcohen48.tap.api.v1.ConnectionEntry as ConnectionEntryProto
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.DisconnectRequest
import io.github.noamcohen48.tap.api.v1.DisconnectResponse
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.ExecuteResponse
import io.github.noamcohen48.tap.api.v1.Hold
import io.github.noamcohen48.tap.api.v1.InfoRequest
import io.github.noamcohen48.tap.api.v1.InfoResponse
import io.github.noamcohen48.tap.api.v1.ListConnectionsRequest
import io.github.noamcohen48.tap.api.v1.ListConnectionsResponse
import io.github.noamcohen48.tap.api.v1.ObserveRequest
import io.github.noamcohen48.tap.api.v1.ObserveResponse
import io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY
import io.grpc.ManagedChannel
import io.grpc.Server
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Held connections, [TapClient.connections], [TapClient.resume] and [TapConnection.attachedDevices] against in-process fakes. */
@OptIn(ExperimentalTapApi::class)
class HeldConnectionTest {
    private lateinit var connections: FakeConnections
    private lateinit var devices: FakeDevices
    private lateinit var server: Server
    private lateinit var channel: ManagedChannel

    @BeforeEach
    fun start() {
        val name = InProcessServerBuilder.generateName()
        connections = FakeConnections()
        devices = FakeDevices()
        server =
            InProcessServerBuilder
                .forName(name)
                .directExecutor()
                .addService(connections)
                .addService(devices)
                .build()
                .start()
        channel = InProcessChannelBuilder.forName(name).directExecutor().build()
    }

    @AfterEach
    fun stop() {
        channel.shutdownNow()
        server.shutdownNow()
    }

    private fun client() = TapClient("inprocess:test", channel)

    @Test
    fun `connect with a hold sends it and opens no liveness stream`() =
        runBlocking<Unit> {
            val connection = client().connect("agent", hold = 15.minutes)
            val request = connections.connects.single()
            assertEquals("agent", request.name)
            assertEquals(15.minutes.inWholeMilliseconds, request.hold.idleTimeoutMs)
            assertEquals(0, connections.observes.get())
            assertEquals("agent", connection.name)
            assertEquals(15.minutes, connection.hold)
            assertTrue(connection.isUsable)
        }

    @Test
    fun `connections maps held and observed entries`() =
        runBlocking<Unit> {
            connections.listed += held("conn-held", "agent", device("dev-1", "emulator-5554", 3))
            connections.listed += ConnectionEntryProto.newBuilder().setClientConnectionId("conn-obs").setName("test").setIdleMs(0).build()
            val listed = client().connections()
            assertEquals(2, listed.size)
            val agent = listed.first { it.name == "agent" }
            assertEquals(10.minutes, agent.hold)
            assertEquals(2.seconds, agent.idle)
            assertEquals(listOf(AttachedDeviceEntry("dev-1", "emulator-5554", 3, learnedPackages = listOf("com.shop"))), agent.attachedDevices)
            assertNull(listed.first { it.name == "test" }.hold)
        }

    @Test
    fun `resume finds the held connection by name and drives its devices without attaching`() =
        runBlocking<Unit> {
            connections.listed += ConnectionEntryProto.newBuilder().setClientConnectionId("conn-obs").setName("agent").build()
            connections.listed += held("conn-held", "agent", device("dev-1", "emulator-5554", 3))
            val connection = client().resume("agent")
            assertEquals("conn-held", connection.id)
            assertEquals(10.minutes, connection.hold)
            val device = connection.attachedDevices().single()
            assertSame(device, connection.attachedDevices().single())
            assertEquals("emulator-5554", device.serial)
            assertEquals(3, device.generation)
            assertEquals(listOf("com.shop"), device.learnedPackages)
            tapScope { device.pressBack() }
            val execute = devices.executes.single()
            assertEquals("conn-held", execute.clientConnectionId)
            assertEquals("dev-1", execute.attachedDeviceId)
            assertEquals(0, connections.disconnects.size)
        }

    @Test
    fun `resume of an unknown or observed name fails`() =
        runBlocking<Unit> {
            connections.listed += ConnectionEntryProto.newBuilder().setClientConnectionId("conn-obs").setName("test").build()
            assertFailsWith<TapException> { client().resume("test") }
            assertFailsWith<TapException> { client().resume("missing") }
            Unit
        }

    @Test
    fun `attachedDevices fails once the connection is gone and close disconnects it`() =
        runBlocking<Unit> {
            connections.listed += held("conn-held", "agent")
            val connection = client().resume("agent")
            connections.listed.clear()
            assertFailsWith<TapException> { connection.attachedDevices() }
            connection.close()
            assertEquals(listOf("conn-held"), connections.disconnects)
        }

    private fun device(
        id: String,
        serial: String,
        generation: Long,
    ) = AttachedDeviceEntryProto
        .newBuilder()
        .setAttachedDeviceId(id)
        .setSerial(serial)
        .setGeneration(generation)
        .addLearnedPackages("com.shop")
        .setLearn(true)
        .build()

    private fun held(
        id: String,
        name: String,
        vararg attached: AttachedDeviceEntryProto,
    ) = ConnectionEntryProto
        .newBuilder()
        .setClientConnectionId(id)
        .setName(name)
        .setHold(Hold.newBuilder().setIdleTimeoutMs(10.minutes.inWholeMilliseconds))
        .setIdleMs(2_000)
        .addAllAttachedDevices(attached.toList())
        .build()

    private class FakeConnections : ClientConnectionServiceGrpcKt.ClientConnectionServiceCoroutineImplBase() {
        val connects = CopyOnWriteArrayList<ConnectRequest>()
        val disconnects = CopyOnWriteArrayList<String>()
        val observes = AtomicInteger(0)
        val listed = CopyOnWriteArrayList<ConnectionEntryProto>()

        override suspend fun info(request: InfoRequest): InfoResponse = InfoResponse.newBuilder().setApiCompatibility(TAP_API_COMPATIBILITY).build()

        override suspend fun connect(request: ConnectRequest): ConnectResponse {
            connects += request
            return ConnectResponse.newBuilder().setClientConnectionId("conn-new").build()
        }

        override fun observe(request: ObserveRequest): Flow<ObserveResponse> =
            flow {
                observes.incrementAndGet()
            }

        override suspend fun listConnections(request: ListConnectionsRequest): ListConnectionsResponse =
            ListConnectionsResponse.newBuilder().addAllConnections(listed).build()

        override suspend fun disconnect(request: DisconnectRequest): DisconnectResponse {
            disconnects += request.clientConnectionId
            return DisconnectResponse.getDefaultInstance()
        }
    }

    private class FakeDevices : DeviceServiceGrpcKt.DeviceServiceCoroutineImplBase() {
        val executes = CopyOnWriteArrayList<ExecuteRequest>()

        override suspend fun execute(request: ExecuteRequest): ExecuteResponse {
            executes += request
            return ExecuteResponse
                .newBuilder()
                .setResult(CommandResult.newBuilder().setDone(Done.getDefaultInstance()))
                .build()
        }
    }
}
