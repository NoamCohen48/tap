package io.github.noamcohen48.tap.companion

import android.os.Build
import com.trinadhthatakula.wadb.WadbSession
import io.github.noamcohen48.tap.host.shellQuote
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

internal const val LOCALHOST = "127.0.0.1"
internal const val COMPANION_DRIVER_PORT = 27188

internal data class DriverLaunch(val id: String = UUID.randomUUID().toString(), val secret: ByteArray = randomBytes()) {
    val encodedSecret: String get() = Base64.getUrlEncoder().withoutPadding().encodeToString(secret)
}

internal fun randomBytes() = ByteArray(32).also(SecureRandom()::nextBytes)

/** One authenticated connection owned by the Companion process. Closing it releases the driver. */
internal class ShellBridge private constructor(private val socket: Socket) : Closeable {
    private val input = DataInputStream(socket.getInputStream())
    private val output = DataOutputStream(socket.getOutputStream())

    fun ping() = request("PING")
    fun startDriver(launch: DriverLaunch) = request("START", launch.id, launch.encodedSecret)
    fun openSettings() = request("SETTINGS")
    fun openApp(launcher: String) = request("OPEN_APP", launcher)
    /** Lets Ask Tap draw its card over other apps, which the user would otherwise allow in Settings. */
    fun allowOverlay() = request("ALLOW_OVERLAY")
    /** Ends a driver that someone else started, too. */
    fun stopAnyDriver() = request("STOP_ANY")
    fun removeDriver() = slowly { request("REMOVE_DRIVER") }
    fun stopDriver() = request("STOP")

    fun install(apk: File, instrumentation: Boolean) = slowly {
        output.writeUTF(if (instrumentation) "INSTALL_RUNNER" else "INSTALL_DRIVER")
        output.writeLong(apk.length())
        apk.inputStream().use { it.copyTo(output) }
        output.flush()
        readResult()
    }

    /** Android's package manager can take this long to replace a package. */
    private fun slowly(action: () -> Unit) {
        socket.soTimeout = 110_000
        try {
            action()
        } finally {
            socket.soTimeout = 15_000
        }
    }

    private fun request(action: String, vararg args: String) {
        output.writeUTF(action)
        args.forEach(output::writeUTF)
        output.flush()
        readResult()
    }

    private fun readResult() {
        val result = input.readUTF()
        if (result.isEmpty()) return
        TapLog.add("phone", result)
        error(result.lineSequence().first()) // What follows is Android's own output, for the log.
    }

    override fun close() = socket.close()

    companion object {
        fun start(adb: WadbSession, companionApk: String): ShellBridge {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) error("Phone control requires Android 12 or later.")
            return start(companionApk) { command ->
                val boot = adb.shell("/system/bin/nohup /system/bin/sh -c ${shellQuote(command)} </dev/null >/dev/null 2>&1 &")
                check(boot.exitCode == 0) { "Android could not start Tap’s shell helper." }
            }
        }

        /** [launch] runs a command as Android's shell user and does not wait for it to end. */
        fun start(companionApk: String, launch: (String) -> Unit): ShellBridge {
            val token = randomBytes()
            try {
                ServerSocket(0, 4, InetAddress.getByName(LOCALHOST)).use { listener ->
                    val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(token)
                    val command = "CLASSPATH=${shellQuote(companionApk)} /system/bin/app_process " +
                        "/system/bin --nice-name=tap_companion_shell ${ShellBridgeMain::class.java.name} " +
                        "${listener.localPort} $encoded"
                    launch(command)
                    listener.soTimeout = 1_000
                    val deadline = System.nanoTime() + 8_000_000_000
                    while (System.nanoTime() < deadline) {
                        val candidate = try {
                            listener.accept()
                        } catch (_: SocketTimeoutException) {
                            continue
                        }
                        candidate.soTimeout = 600
                        val received = ByteArray(token.size)
                        val authenticated = runCatching {
                            DataInputStream(candidate.getInputStream()).readFully(received)
                            MessageDigest.isEqual(token, received)
                        }.getOrDefault(false)
                        if (authenticated) {
                            candidate.soTimeout = 15_000
                            return ShellBridge(candidate)
                        }
                        candidate.close()
                    }
                    error("Tap’s shell helper did not connect.")
                }
            } finally {
                token.fill(0)
            }
        }
    }
}
