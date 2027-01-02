package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.host.DRIVER_PACKAGE
import io.github.noamcohen48.tap.host.DRIVER_TEST_PACKAGE
import io.github.noamcohen48.tap.host.DRIVER_TEST_RUNNER
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Started as Android shell through Wireless debugging. Its only client is the bootstrapping app. */
object ShellBridgeMain {
    private const val COMPANION_PACKAGE = "io.github.noamcohen48.tap.companion"
    private const val DRIVER_BUSY =
        "Tap’s driver is already in use. If nothing else is using it, open Phone control, then Driver, and reinstall it."
    private var commandOutput = ""
    private val COMPONENT = Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.\$]+")

    @JvmStatic
    fun main(args: Array<String>) {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(LOCALHOST, args[0].toInt()), 5_000)
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            output.write(Base64.getUrlDecoder().decode(args[1]))
            output.flush()
            Instrumentation().use { driver ->
                while (true) {
                    val action = input.readUTF()
                    commandOutput = ""
                    val error = try {
                        when (action) {
                            "PING" -> Unit
                            "START" -> driver.start(input.readUTF(), input.readUTF())
                            "SETTINGS" -> {
                                check(driver.running) { "Start the Tap driver first." }
                                check(runCommand("am", "start", "-S", "-W", "-a", "android.settings.SETTINGS", "-p", SETTINGS_PACKAGE) == 0) {
                                    "Android could not open Settings."
                                }
                            }
                            "OPEN_APP" -> {
                                val component = input.readUTF()
                                check(driver.running) { "Start the Tap driver first." }
                                require(component.length <= 512 && COMPONENT.matches(component)) { "Invalid app launcher." }
                                check(runCommand("am", "start", "-W", "-a", "android.intent.action.MAIN",
                                    "-c", "android.intent.category.LAUNCHER", "-n", component) == 0
                                ) { "Android could not open this app." }
                            }
                            "INSTALL_DRIVER", "INSTALL_RUNNER" -> install(input, action == "INSTALL_RUNNER")
                            "ALLOW_OVERLAY" -> check(
                                runCommand("appops", "set", COMPANION_PACKAGE, "SYSTEM_ALERT_WINDOW", "allow") == 0,
                            ) { "Android did not let Ask Tap show over other apps." }
                            "STOP" -> driver.close()
                            "STOP_ANY" -> {
                                driver.close()
                                runCommand("am", "force-stop", DRIVER_PACKAGE)
                            }
                            "REMOVE_DRIVER" -> {
                                driver.close()
                                for (name in listOf(DRIVER_TEST_PACKAGE, DRIVER_PACKAGE)) uninstall(name)
                            }
                            else -> error("Unknown shell helper operation.")
                        }
                        ""
                    } catch (failure: Exception) {
                        failure.message.orEmpty().ifEmpty { "The shell helper could not complete the operation." } +
                            if (commandOutput.isEmpty()) "" else "\n$commandOutput"
                    }
                    output.writeUTF(error.take(1_500))
                    output.flush()
                }
            }
        }
    }

    private fun install(input: DataInputStream, instrumentation: Boolean) {
        val size = input.readLong()
        require(size in 1..32L * 1024 * 1024) { "Invalid bundled APK size." }
        val apk = File.createTempFile("tap-bundled-", ".apk", File("/data/local/tmp"))
        try {
            apk.outputStream().buffered().use { output ->
                val buffer = ByteArray(32 * 1024)
                var remaining = size
                while (remaining > 0) {
                    val count = minOf(remaining, buffer.size.toLong()).toInt()
                    input.readFully(buffer, 0, count)
                    output.write(buffer, 0, count)
                    remaining -= count
                }
            }
            check(runCommand("pidof", DRIVER_PACKAGE) == 1) { DRIVER_BUSY }
            val options = if (instrumentation) arrayOf("-r", "-t") else arrayOf("-r")
            if (runCommand("pm", "install", *options, apk.absolutePath, timeoutSeconds = 35) == 0) return
            // Android refuses an update signed with another key or to an older version. The driver keeps
            // nothing, so the old one can go.
            uninstall(if (instrumentation) DRIVER_TEST_PACKAGE else DRIVER_PACKAGE)
            check(runCommand("pm", "install", *options, apk.absolutePath, timeoutSeconds = 35) == 0) {
                "Android could not install Tap’s driver. Check that the phone has free space."
            }
        } finally {
            apk.delete()
        }
    }

    private fun uninstall(name: String) {
        runCommand("pm", "uninstall", name, timeoutSeconds = 20)
        check(runCommand("pm", "path", name) != 0) { "Android could not remove the old Tap driver." }
    }

    private class Instrumentation : AutoCloseable {
        private var process: Process? = null
        val running: Boolean get() = process?.isAlive == true

        fun start(sessionId: String, secret: String) {
            UUID.fromString(sessionId)
            require(Base64.getUrlDecoder().decode(secret).size == 32) { "Invalid driver session." }
            check(!running && runCommand("pidof", DRIVER_PACKAGE) == 1) { DRIVER_BUSY }
            val child = ProcessBuilder(
                "/system/bin/am", "instrument", "-w", "-r",
                "-e", "class", "$DRIVER_PACKAGE.TapDriverServerTest",
                "-e", "tapSession", sessionId,
                "-e", "tapGeneration", "1",
                "-e", "tapSecret", secret,
                "-e", "tapPort", COMPANION_DRIVER_PORT.toString(),
                "-e", "tapHeartbeatTimeoutMs", "15000",
                DRIVER_TEST_RUNNER,
            ).redirectErrorStream(true).start()
            process = child
            val ready = CompletableFuture<Boolean>()
            val marker = "TAP_READY session=$sessionId generation=1 port=$COMPANION_DRIVER_PORT instance="
            thread(name = "Tap instrumentation output", isDaemon = true) {
                try {
                    child.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { if (marker in it) ready.complete(true) }
                    }
                } finally {
                    ready.complete(false)
                }
            }
            try {
                check(ready.get(10, TimeUnit.SECONDS)) { "The Tap driver exited before it was ready." }
            } catch (_: java.util.concurrent.TimeoutException) {
                close()
                error("The Tap driver did not start in time.")
            }
        }

        override fun close() {
            val child = process ?: return
            process = null
            if (!child.waitFor(2, TimeUnit.SECONDS)) {
                try {
                    runCommand("am", "force-stop", DRIVER_PACKAGE)
                } finally {
                    child.destroy()
                }
            }
        }
    }

    private fun runCommand(vararg tokens: String, timeoutSeconds: Long = 8): Int {
        val command = ProcessBuilder("/system/bin/${tokens.first()}", *tokens.drop(1).toTypedArray())
            .redirectErrorStream(true)
            .start()
        command.outputStream.close()
        val said = CompletableFuture.supplyAsync { command.inputStream.bufferedReader().readText() }
        if (!command.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            command.destroy()
            error("Android did not finish the operation in time.")
        }
        commandOutput = "${tokens.first()} ended with ${command.exitValue()}: ${said.get(2, TimeUnit.SECONDS).trim().take(1_000)}"
        return command.exitValue()
    }
}
