package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY
import io.github.noamcohen48.tap.api.v1.TAP_API_VERSION
import io.grpc.ManagedChannelBuilder
import io.grpc.Status
import io.grpc.StatusRuntimeException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Which server in a shared state dir the client uses, and what it says about the others. */
class DaemonDiscoveryTest {
    private val root = Files.createTempDirectory("tap-discovery")
    private val live = ConcurrentHashMap.newKeySet<String>()
    private val ours = root.resolve("epoch-$TAP_API_COMPATIBILITY")
    private val next = root.resolve("epoch-${TAP_API_COMPATIBILITY + 1}")
    private val base = "no running tap server for API epoch $TAP_API_COMPATIBILITY in $root; run `tap start`"

    // Channels are never used to connect: the fake probe answers by the address they were made for.
    private val deps =
        DaemonDiscovery.DiscoveryDeps(
            channelFactory = { address -> ManagedChannelBuilder.forTarget(address).usePlaintext().build() },
            infoProbe = { channel ->
                if (channel.authority() !in live) throw StatusRuntimeException(Status.UNAVAILABLE)
            },
        )

    private fun server(
        directory: Path,
        port: Int,
        version: String,
        answers: Boolean = true,
    ) {
        Files.createDirectories(directory)
        Files.writeString(directory.resolve("daemon.json"), """{"port":$port,"daemonVersion":"$version"}""")
        if (answers) live.add("127.0.0.1:$port")
    }

    private suspend fun failure(): String? = assertFailsWith<TapException> { DaemonDiscovery.localEndpoint(root, deps) }.message

    @Test
    fun `a live server from an old tap is not used but named`() =
        runBlocking<Unit> {
            server(root, 1, "0.5.0")
            assertNull(DaemonDiscovery.running(root, deps))
            assertEquals(
                "$base. Running there: tap 0.5.0, which this client cannot use; start the `tap` that matches " +
                    "this client (tap-client $TAP_API_VERSION), both can run together",
                failure(),
            )
        }

    @Test
    fun `a live server of another epoch is named`() =
        runBlocking<Unit> {
            server(next, 1, "0.7.0")
            assertEquals(
                "$base. Running there: tap 0.7.0 (API epoch ${TAP_API_COMPATIBILITY + 1}), which this client cannot " +
                    "use; start the `tap` that matches this client (tap-client $TAP_API_VERSION), both can run together",
                failure(),
            )
        }

    @Test
    fun `dead and malformed other servers are not named`() =
        runBlocking<Unit> {
            server(next, 1, "0.7.0", answers = false)
            val malformed = Files.createDirectories(root.resolve("epoch-${TAP_API_COMPATIBILITY + 2}"))
            Files.writeString(malformed.resolve("daemon.json"), "not json")
            server(root.resolve("epoch-x"), 2, "0.8.0")
            Files.writeString(root.resolve("epoch-${TAP_API_COMPATIBILITY + 3}"), "a file")
            assertEquals(base, failure())
        }

    @Test
    fun `with two epochs live the client uses its own`() =
        runBlocking<Unit> {
            server(next, 1, "0.7.0")
            server(ours, 2, TAP_API_VERSION)
            assertEquals("127.0.0.1:2", DaemonDiscovery.running(root, deps))
            assertEquals("127.0.0.1:2", DaemonDiscovery.localEndpoint(root, deps).address)
        }
}
