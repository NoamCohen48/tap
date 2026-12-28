package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.ClientConnectionServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.InfoRequest
import io.github.noamcohen48.tap.api.v1.TAP_API_COMPATIBILITY
import io.github.noamcohen48.tap.api.v1.TAP_API_VERSION
import io.grpc.Channel
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Finds a running server; never starts one (see [TapDaemonProcess]). */
object DaemonDiscovery {
    private val EPOCH_DIRECTORY = Regex("""epoch-([0-9]+)""")

    /**
     * Per-call probe dependencies for [running]. Immutable: each [running] invocation gets
     * its own instance, so parallel tests stay deterministic with no shared mutation.
     * Production uses the defaults (real plaintext channel, real `Info` probe, 2 s own
     * timeout); tests pass fakes for this invocation only.
     */
    internal data class DiscoveryDeps(
        val channelFactory: (String) -> ManagedChannel = { address ->
            ManagedChannelBuilder.forTarget(address).usePlaintext().build()
        },
        val infoProbe: suspend (Channel) -> Unit = { channel ->
            ClientConnectionServiceGrpcKt
                .ClientConnectionServiceCoroutineStub(channel)
                .withDeadlineAfter(2, TimeUnit.SECONDS)
                .info(InfoRequest.getDefaultInstance())
            Unit
        },
        val probeTimeoutMs: Long = 2_000L,
    )

    /** `TAP_STATE_DIR` or `~/.tap`: the root that every server's state lives under. */
    fun stateDir(): Path =
        System.getenv("TAP_STATE_DIR")?.let(Path::of)
            ?: Path.of(System.getProperty("user.home"), ".tap")

    /** The token for an explicitly given address: `tap.token` / `TAP_TOKEN`, else null. */
    fun explicitToken(): String? = (System.getProperty("tap.token") ?: System.getenv("TAP_TOKEN"))?.takeIf { it.isNotBlank() }

    /**
     * `tap.server` / `TAP_SERVER`, else the address of a live server of this client's API epoch
     * in [stateDir]. Probes the descriptor with `Info` over a short-lived coroutine stub; a dead
     * descriptor fails with "no running tap server for API epoch N in DIR; run `tap start`".
     */
    suspend fun resolve(): String = resolveEndpoint().address

    /**
     * [resolve] plus the token: an explicit `tap.server` / `TAP_SERVER` pairs with
     * [explicitToken]; a discovered server with the token in its `daemon.json`.
     */
    suspend fun resolveEndpoint(): DaemonEndpoint {
        (System.getProperty("tap.server") ?: System.getenv("TAP_SERVER"))
            ?.takeIf { it.isNotBlank() }
            ?.let { return DaemonEndpoint(it, explicitToken()) }
        return localEndpoint(stateDir(), DiscoveryDeps())
    }

    /** [resolveEndpoint] without an explicit address: this client's server in the state dir [root]. */
    internal suspend fun localEndpoint(
        root: Path,
        deps: DiscoveryDeps,
    ): DaemonEndpoint = runningEndpoint(root, deps) ?: throw TapException(noServerMessage(root, deps))

    /** The directory of the server this client can use, under the state dir [root]. */
    internal fun serverDir(root: Path): Path = root.resolve("epoch-$TAP_API_COMPATIBILITY")

    /** Why discovery failed, naming the servers that are running in [root] for other clients. */
    private suspend fun noServerMessage(
        root: Path,
        deps: DiscoveryDeps,
    ): String {
        val message = "no running tap server for API epoch $TAP_API_COMPATIBILITY in $root; run `tap start`"
        val quick = deps.copy(probeTimeoutMs = minOf(deps.probeTimeoutMs, 500L))
        val running =
            otherDescriptors(root)
                .filter { (_, descriptor) -> alive(descriptor.endpoint(), quick) }
                .map { (epoch, descriptor) ->
                    val name = "tap ${descriptor.daemonVersion ?: "of an unknown version"}"
                    if (epoch == null) name else "$name (API epoch $epoch)"
                }
        if (running.isEmpty()) return message
        val together = if (running.size == 1) "both" else "all"
        return "$message. Running there: ${running.joinToString()}, which this client cannot use; start the " +
            "`tap` that matches this client (tap-client $TAP_API_VERSION), $together can run together"
    }

    /**
     * The servers recorded for other API epochs, with their epoch; a null epoch is the one Tap
     * 0.5.0 and older wrote in [root] itself.
     */
    private fun otherDescriptors(root: Path): List<Pair<Int?, Descriptor>> {
        val ours = serverDir(root).fileName.toString()
        val epochs =
            runCatching { Files.list(root).use { it.iterator().asSequence().map { entry -> entry.fileName.toString() }.toList() } }
                .getOrDefault(emptyList())
                .filter { it != ours }
                .mapNotNull { name ->
                    val epoch = EPOCH_DIRECTORY.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()
                    if (epoch == null) null else epoch to name
                }.sortedBy { it.first }
        val legacy: List<Pair<Int?, Descriptor?>> = listOf(null to readDescriptor(root))
        return (legacy + epochs.map { (epoch, name) -> epoch to readDescriptor(root.resolve(name)) })
            .mapNotNull { (epoch, descriptor) -> descriptor?.let { epoch to it } }
    }

    /** Address of this client's server in the state dir [dir], if it answers `Info`. */
    suspend fun running(dir: Path = stateDir()): String? = running(dir, DiscoveryDeps())

    /**
     * Per-call injectable [running]: tests pass their own channel factory and suspending
     * info probe for this invocation only. Exercises the same [alive] implementation as
     * production (own-timeout ownership, cancellation catch/rethrow, NonCancellable
     * shutdown/await); only the dependencies differ.
     */
    internal suspend fun running(
        dir: Path,
        deps: DiscoveryDeps,
    ): String? = runningEndpoint(dir, deps)?.address

    private suspend fun runningEndpoint(
        root: Path,
        deps: DiscoveryDeps,
    ): DaemonEndpoint? {
        val endpoint = readDescriptor(serverDir(root))?.endpoint() ?: return null
        return if (alive(endpoint, deps)) endpoint else null
    }

    /** The `tap` executable: `tap.bin` / `TAP_BIN`, else `tap` on `PATH`. */
    fun findBinary(): String? =
        (System.getProperty("tap.bin") ?: System.getenv("TAP_BIN"))?.takeIf { it.isNotBlank() }
            ?: System
                .getenv("PATH")
                .orEmpty()
                .split(java.io.File.pathSeparator)
                .map { Path.of(it, "tap") }
                .firstOrNull { Files.isExecutable(it) }
                ?.toString()

    /** `daemon.json` contents the client needs: the port, the bearer token and, to name it, the version. */
    internal data class Descriptor(
        val port: Int,
        val token: String?,
        val daemonVersion: String? = null,
    ) {
        fun endpoint() = DaemonEndpoint("127.0.0.1:$port", token)
    }

    /** Parses `daemon.json` in [dir]; null when absent, unreadable, not JSON or without a port. */
    internal fun readDescriptor(dir: Path): Descriptor? =
        runCatching {
            val json = Json.parseToJsonElement(Files.readString(dir.resolve("daemon.json"))).jsonObject
            val port = json["port"]?.jsonPrimitive?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1..65535 } ?: return null
            val token = json["token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val version = (json["daemonVersion"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            Descriptor(port, token, version)
        }.getOrNull()

    private suspend fun alive(
        endpoint: DaemonEndpoint,
        deps: DiscoveryDeps,
    ): Boolean {
        val channel = deps.channelFactory(endpoint.address)
        try {
            // Own-timeout ownership: a null return is our probe timing out (dead server
            // -> false); an outer CancellationException (including TimeoutCancellationException
            // from an outer withTimeout) propagates with its identity intact, never mapped.
            val answered =
                withTimeoutOrNull(deps.probeTimeoutMs) {
                    deps.infoProbe(authorized(channel, endpoint.token))
                    true
                } ?: return false
            return answered
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                channel.shutdownNow()
                channel.awaitTermination(2, TimeUnit.SECONDS)
            }
        }
    }
}
