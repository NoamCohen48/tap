package io.github.noamcohen48.tap.host

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.UUID
import java.util.concurrent.TimeUnit

data class EmulatorLaunch(val id: UUID, val serial: String)

private fun environment(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }

internal fun requireLocalAdb(environment: (String) -> String? = ::environment): Int {
    val socket = environment("ADB_SERVER_SOCKET")
    val address = environment("ANDROID_ADB_SERVER_ADDRESS")
    val configuredPort = environment("ANDROID_ADB_SERVER_PORT")
    val local = setOf("localhost", "127.0.0.1", "::1", "[::1]")
    val socketPort = socket?.let { Regex("tcp:(?:localhost|127\\.0\\.0\\.1|\\[::1\\]):([0-9]+)").matchEntire(it)?.groupValues?.get(1) }
    if ((address != null && address !in local) || (socket != null && socketPort == null)) {
        throw EmulatorUnavailableException("Emulator controls require a local ADB server")
    }
    val port = (socketPort ?: configuredPort ?: "5037").toIntOrNull()?.takeIf { it in 1..65535 }
        ?: throw EmulatorUnavailableException("Invalid local ADB server port")
    if (socketPort != null && configuredPort != null && configuredPort.toIntOrNull() != port) {
        throw EmulatorUnavailableException("ADB_SERVER_SOCKET and ANDROID_ADB_SERVER_PORT must select the same port")
    }
    return port
}

internal fun runningCameraHasVirtualScene(hardware: Path): Boolean {
    val running = readIni(hardware)
    return listOf("hw.camera.front", "hw.camera.back").any { running.getProperty(it) == "virtualscene" }
}

private fun readIni(path: Path): Properties =
    Properties().apply {
        if (Files.isRegularFile(path)) Files.newBufferedReader(path).use(::load)
    }

/** Explicit lifecycle over local, pre-provisioned AVDs. Only a process this object started can be stopped. */
class EmulatorLifecycle(
    private val adb: Adb,
    private val journalRoot: Path,
    private val stateDir: Path,
) {
    private data class Running(val launch: EmulatorLaunch, val name: String, val process: Process)

    private val mutex = Mutex()
    private val launches = mutableMapOf<UUID, Running>()

    suspend fun list(): List<String> =
        withContext(Dispatchers.IO) {
            val log = Files.createTempFile("tap-list-avds-", ".log")
            try {
                val process = startProcess(listOf(emulatorExecutable(), "-list-avds"), log)
                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    throw EmulatorUnavailableException("Listing Android AVDs took too long")
                }
                if (process.exitValue() != 0) throw EmulatorUnavailableException("The emulator could not list AVDs")
                Files.readAllLines(log).map(String::trim).filter(emulatorName::matches).distinct().sorted()
            } finally {
                Files.deleteIfExists(log)
            }
        }

    suspend fun start(avd: String, port: Int, id: UUID, headless: Boolean, noSnapshot: Boolean): EmulatorLaunch {
        require(emulatorName.matches(avd) && !avd.startsWith("-")) { "invalid AVD name" }
        val serial = "emulator-$port"
        require(localEmulatorSerial(serial)) { "console_port must be even and in 5554..5682" }
        val adbPort = requireLocalAdb()
        return mutex.withLock {
            require(id !in launches) { "launch_id has already been used" }
            require(launches.values.none { it.process.isAlive && (it.name == avd || it.launch.serial == serial) }) {
                "This AVD or port already has a live Tap launch"
            }
            if (avd !in list()) throw EmulatorUnavailableException("AVD $avd is not installed on the Tap host")
            SessionJournalStore(journalRoot, serial).acquireLease().use {
                adb.emulator.startAdbServer(adbPort)
                withContext(Dispatchers.IO) {
                    if (!portsAvailable(port)) throw EmulatorUnavailableException("Emulator ports $port and ${port + 1} must be free")
                    val logs = Files.createDirectories(stateDir.resolve("emulators"))
                    val args = buildList {
                        addAll(listOf(emulatorExecutable(), "-avd", avd, "-port", port.toString()))
                        if (headless) addAll(listOf("-no-window", "-gpu", "swiftshader"))
                        if (noSnapshot) add("-no-snapshot")
                    }
                    val launch = EmulatorLaunch(id, serial)
                    val process = startProcess(args, logs.resolve("$id.log"), adbPort)
                    launches[id] = Running(launch, avd, process)
                    launch
                }
            }
        }
    }

    suspend fun waitReady(id: UUID, timeoutMs: Long): String {
        require(timeoutMs in 1..600_000) { "timeout_ms must be in 1..600000" }
        val running = mutex.withLock { find(id) }
        val serial = running.launch.serial
        var polls = 0
        var lastObservation: String? = null
        return withTimeoutOrNull(timeoutMs) {
            while (running.process.isAlive) {
                polls++
                try {
                    if (adb.emulator.ready(serial, running.name) && running.process.isAlive) return@withTimeoutOrNull serial
                    lastObservation = "Android or the package manager is still starting"
                } catch (error: AdbTimeoutException) {
                    lastObservation = error.message
                } catch (error: AdbCommandException) {
                    lastObservation = error.message
                }
                delay(250)
            }
            throw EmulatorUnavailableException("Emulator $serial exited before readiness. See its daemon launch log.")
        } ?: throw HostWaitTimeoutException("emulator readiness", serial, timeoutMs, polls, lastObservation)
    }

    suspend fun stop(id: UUID) {
        mutex.withLock {
            val running = find(id)
            SessionJournalStore(journalRoot, running.launch.serial).acquireLease().use {
                withContext(Dispatchers.IO) {
                    if (running.process.isAlive) {
                        running.process.destroy()
                        if (!running.process.waitFor(15, TimeUnit.SECONDS)) {
                            throw EmulatorEffectUnknownException(
                                running.launch.serial,
                                IOException("The launched emulator has not exited"),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun find(id: UUID): Running =
        launches[id] ?: throw EmulatorUnavailableException("No emulator launch with this ID is known to this daemon")

    private fun emulatorExecutable(): String {
        val name = if (System.getProperty("os.name").startsWith("Windows")) "emulator.exe" else "emulator"
        val candidates =
            sequenceOf(environment("ANDROID_HOME"), environment("ANDROID_SDK_ROOT"))
                .filterNotNull()
                .map { Path.of(it, "emulator", name) } +
                environment("PATH").orEmpty().split(java.io.File.pathSeparator).asSequence()
                    .filter(String::isNotBlank).map { Path.of(it, name) }
        return candidates.firstOrNull(Files::isExecutable)?.toAbsolutePath()?.toString()
            ?: throw EmulatorUnavailableException("Install Android Emulator on the daemon host and set ANDROID_HOME or PATH")
    }

    private fun startProcess(args: List<String>, log: Path, adbPort: Int? = null): Process =
        try {
            ProcessBuilder(args).redirectErrorStream(true).redirectOutput(log.toFile()).apply {
                if (adbPort != null) environment()["ANDROID_ADB_SERVER_PORT"] = adbPort.toString()
            }.start().also { it.outputStream.close() }
        } catch (error: IOException) {
            throw EmulatorUnavailableException("Could not launch Android Emulator: ${error.message}")
        }

    private fun portsAvailable(port: Int): Boolean =
        try {
            ServerSocket().use { console ->
                ServerSocket().use { adbPort ->
                    val loopback = InetAddress.getByName("127.0.0.1")
                    console.reuseAddress = true
                    adbPort.reuseAddress = true
                    console.bind(InetSocketAddress(loopback, port))
                    adbPort.bind(InetSocketAddress(loopback, port + 1))
                }
            }
            true
        } catch (_: IOException) {
            false
        }
}
