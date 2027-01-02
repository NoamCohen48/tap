package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.protocol.Responses
import java.nio.file.Path
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.io.TempDir

/**
 * Opens a [DeviceSession] without a device: a [FakeAdb] for every typed ADB call, a
 * [FakeProcess] (via [ProcessStarter]) for the instrumentation child, and a [FakeDriverServer]
 * for the authenticated driver connection.
 */
abstract class DeviceSessionFixture {
    @TempDir
    lateinit var tempDir: Path

    protected val serial = "emulator-5554"

    /** A fake whose canned replies open a full session with the forward landing on [hostPort].
     * The driver package is absent during recovery and present (pid 4242) once started. */
    protected fun openAdb(
        hostPort: Int,
        executable: String = "fake-adb",
    ): FakeAdb {
        lateinit var adb: FakeAdb
        adb =
            FakeAdb(
                mapOf(
                    "shell cat /proc/sys/kernel/random/boot_id" to ok("boot-1"),
                    "shell am force-stop $DRIVER_PACKAGE" to ok(""),
                    "shell input keyevent KEYCODE_WAKEUP" to ok(""),
                    "shell wm dismiss-keyguard" to ok(""),
                    "forward tcp:0 tcp:$DEVICE_PORT" to ok(hostPort.toString()),
                    "shell cat /proc/4242/stat" to
                        ok("4242 (app_process) S 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 99999 20 21"),
                    "forward --remove tcp:$hostPort" to ok(""),
                ),
                executable,
            )
        // Invoked only after this function returns, so `adb` is always initialized here. The
        // driver is absent during recovery, present once forwarded, and gone again after the
        // second force-stop (recovery's, then cleanup's), mirroring a real force-stop.
        adb.responder = { _, command ->
            when (command) {
                "shell pidof $DRIVER_PACKAGE" -> {
                    val forwarded = adb.calls.any { it.contains("forward tcp:0") }
                    val forceStops = adb.calls.count { it.contains("am force-stop") }
                    if (forwarded && forceStops < 2) ok("4242") else Adb.Result(1, "")
                }

                else -> {
                    null
                }
            }
        }
        return adb
    }

    /**
     * A starter that emits the `TAP_READY` marker for whatever session the command asks for, and
     * hands the session secret from the command to the fake driver: the session generates the
     * secret itself, so the driver only learns it here, before any client connects.
     */
    protected fun readyStarter(
        fake: FakeDriverServer,
        processes: MutableList<FakeProcess>,
    ): ProcessStarter =
        ProcessStarter { command ->
            val args = command.drop(3) // executable, -s, serial

            fun option(name: String): String {
                val index = args.indexOf(name)
                require(index >= 0 && index + 1 < args.size) { "no $name in $command" }
                return args[index + 1]
            }
            fake.secret =
                java.util.Base64
                    .getUrlDecoder()
                    .decode(option("tapSecret"))
            val marker =
                "INSTRUMENTATION_RESULT: ok\n" +
                    "TAP_READY session=${option("tapSession")} " +
                    "generation=${option("tapGeneration")} " +
                    "port=${option("tapPort")} instance=test-instance\n"
            FakeProcess(stdout = marker, exitDelayMs = FakeProcess.NEVER).also(processes::add)
        }

    protected fun sessionConfig(
        adb: Adb,
        fake: FakeDriverServer,
        processes: MutableList<FakeProcess>,
    ): DeviceSessionConfig =
        DeviceSessionConfig(
            serial = serial,
            journalRoot = tempDir.resolve("sessions"),
            adb = adb,
            processStarter = readyStarter(fake, processes),
        )

    protected fun journalStore() = SessionJournalStore(tempDir.resolve("sessions"), serial)

    /** Opens a session over [adb] with the fake driver's health check answered. */
    protected suspend fun openWithState(
        name: String,
        state: FakeDeviceState,
        block: suspend (DeviceSession, FakeAdb) -> Unit,
    ) = openWithDriver(name, state) { session, adb, _ -> block(session, adb) }

    protected suspend fun openWithDriver(
        name: String,
        state: FakeDeviceState,
        deviceSerial: String = serial,
        answers: (command: String) -> Adb.Result? = { null },
        block: suspend (DeviceSession, FakeAdb, FakeDriverServer) -> Unit,
    ) = coroutineScope {
        val secret = ByteArray(32).also(SecureRandom()::nextBytes)
        val fake = FakeDriverServer(name, 1, secret, acceptAnySession = true)
        try {
            val adb = openAdb(fake.port)
            val priorResponder = adb.responder
            adb.responder = { requestSerial, command ->
                answers(command) ?: state.answer(command) ?: priorResponder?.invoke(requestSerial, command) }
            val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, mutableListOf()).copy(serial = deviceSerial)) }
            val health = withTimeout(5_000) { fake.nextFrame() }
            fake.respond(health.requestId, Responses.done(1))
            block(withTimeout(5_000) { opening.await() }, adb, fake)
        } finally {
            fake.close()
        }
    }

    protected suspend fun openSession(
        adb: FakeAdb,
        fake: FakeDriverServer,
    ): DeviceSession =
        coroutineScope {
            val processes = mutableListOf<FakeProcess>()
            val opening = async(Dispatchers.IO) { DeviceSession.open(sessionConfig(adb, fake, processes)) }
            fake.respond(withTimeout(5_000) { fake.nextFrame() }.requestId, Responses.done(1))
            withTimeout(5_000) { opening.await() }
        }
}
