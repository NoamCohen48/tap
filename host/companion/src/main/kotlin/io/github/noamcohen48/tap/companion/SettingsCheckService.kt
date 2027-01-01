package io.github.noamcohen48.tap.companion

import android.content.Context
import android.os.Binder
import android.os.Process
import io.github.noamcohen48.tap.host.DRIVER_PACKAGE
import io.github.noamcohen48.tap.host.DRIVER_TEST_RUNNER
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Nodes
import io.github.noamcohen48.tap.protocol.Selectors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** Shizuku starts this Binder in a shell process and supplies the companion's package context. */
class SettingsCheckService(context: Context) : ISettingsCheck.Stub() {
    private val appUid = context.applicationInfo.uid

    @Synchronized
    override fun runCheck(): String? {
        check(Binder.getCallingUid() == appUid) { "Caller is not Tap Companion" }
        return try {
            runBlocking { checkSettings() }
            null
        } catch (error: Exception) {
            error.message ?: error.javaClass.simpleName
        }
    }

    override fun destroy() {
        check(Binder.getCallingUid() in setOf(appUid, Process.myUid(), 0)) { "Caller cannot stop the Tap check" }
        exitProcess(0)
    }

    private suspend fun checkSettings() {
        check(shell("/system/bin/pidof", DRIVER_PACKAGE) == 1) { "Tap's driver is already running or unavailable." }
        val session = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val encodedKey = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        val instrument = ProcessBuilder(
            "/system/bin/am", "instrument", "-w", "-r",
            "-e", "class", "$DRIVER_PACKAGE.TapDriverServerTest",
            "-e", "tapSession", session,
            "-e", "tapGeneration", "1",
            "-e", "tapSecret", encodedKey,
            "-e", "tapPort", PORT.toString(),
            "-e", "tapHeartbeatTimeoutMs", "15000",
            DRIVER_TEST_RUNNER,
        ).redirectErrorStream(true).start()
        try {
            val ready = CompletableDeferred<Unit>()
            val marker = "TAP_READY session=$session generation=1 port=$PORT instance="
            thread(name = "Tap driver startup", isDaemon = true) {
                try {
                    instrument.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line -> if (marker in line) ready.complete(Unit) }
                    }
                    ready.completeExceptionally(IllegalStateException("The Tap driver exited before it was ready."))
                } catch (error: Exception) {
                    ready.completeExceptionally(error)
                }
            }
            withTimeout(10_000) { ready.await() }
            val client = DriverClient.connect(PORT, session, 1, key)
            try {
                check(shell("/system/bin/am", "start", "-S", "-W", "-a", "android.settings.SETTINGS") == 0) {
                    "Android could not open Settings."
                }
                val network = settingsText("Network & internet")
                client.execute(Commands.waitVisible(network))
                client.execute(Commands.tap(network))
                client.execute(Commands.waitVisible(settingsText("Airplane mode")))
            } finally {
                client.close()
            }
        } finally {
            key.fill(0)
            if (!instrument.waitFor(2, TimeUnit.SECONDS)) instrument.destroy()
        }
    }

    private fun shell(vararg arguments: String): Int {
        val process = ProcessBuilder(*arguments)
            .redirectOutput(java.io.File("/dev/null"))
            .redirectError(java.io.File("/dev/null"))
            .start()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroy()
            error("Android did not finish the Settings operation in time.")
        }
        return process.exitValue()
    }

    private fun settingsText(text: String) =
        Selectors.of(Nodes.allOf(Nodes.packageName("com.android.settings"), Nodes.text(text)))

    private companion object {
        const val PORT = 27188
    }
}
