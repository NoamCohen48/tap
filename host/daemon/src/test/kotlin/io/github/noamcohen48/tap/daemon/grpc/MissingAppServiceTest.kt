package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.Error as CommandError
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.InputOutcome
import io.github.noamcohen48.tap.api.v1.SelectorNarrowing
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.AdbPackages
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Nodes
import io.github.noamcohen48.tap.protocol.Selectors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking

/** A command that found nothing names the app it was about when that app is not installed. */
class MissingAppServiceTest {
    private val pkg = "com.example.shop"

    private inner class Packages(
        private val answer: suspend (String) -> Boolean,
    ) : Adb("fake-adb") {
        val asked = mutableListOf<String>()

        override val packages =
            object : AdbPackages(this) {
                override suspend fun isInstalled(
                    serial: String,
                    packageName: String,
                ): Boolean {
                    assertEquals(AttachedHarness.SERIAL, serial)
                    asked += packageName
                    return answer(packageName)
                }
            }
    }

    private val inApp = Selectors.of(Nodes.allOf(Nodes.packageName(pkg), Nodes.text("Pay")))

    private fun failed(
        code: ErrorCode,
        detail: String? = null,
        build: CommandError.Builder.() -> Unit = {},
    ) = CommandResult.newBuilder().setError(
        CommandError
            .newBuilder()
            .setCode(code)
            .apply { detail?.let(::setDetail) }
            .apply(build),
    )

    @Test
    fun `an action on an app that is not installed says so, and nothing was sent`(): Unit =
        runBlocking {
            val adb = Packages { false }
            AttachedHarness.with(adb) {
                val result =
                    execute(
                        Commands.tap(inApp),
                        failed(ErrorCode.ERR_NOT_FOUND) { setNarrowing(SelectorNarrowing.getDefaultInstance()) },
                    )
                assertEquals(ErrorCode.ERR_AUT_NOT_INSTALLED, result.error.code)
                assertEquals("NOT_FOUND", result.error.detail)
                assertEquals(pkg, result.error.packageName)
                assertEquals("$pkg is not installed; the command reported NOT_FOUND", result.error.message)
                assertFalse(result.error.hasNarrowing())
                assertEquals(InputOutcome.INPUT_OUTCOME_NOT_SENT, result.evidence.inputOutcome)
                assertEquals(listOf(pkg), adb.asked)
            }
        }

    @Test
    fun `waits that saw nothing say so, whichever way they name the app`(): Unit =
        runBlocking {
            val adb = Packages { false }
            AttachedHarness.with(adb) {
                val waits: List<Pair<Command, CommandResult.Builder>> =
                    listOf(
                        Commands.waitVisible(inApp) to failed(ErrorCode.ERR_WAIT_TIMEOUT, "NO_MATCH"),
                        Commands.waitAppVisible(pkg) to failed(ErrorCode.ERR_WAIT_TIMEOUT, "APP_NOT_VISIBLE"),
                        Commands.awaitToast(packageName = pkg) to failed(ErrorCode.ERR_WAIT_TIMEOUT, "NO_TOAST"),
                    )
                waits.forEach { (command, answer) ->
                    val error = execute(command, answer).error
                    assertEquals(ErrorCode.ERR_AUT_NOT_INSTALLED, error.code, command.opCase.name)
                    assertEquals("WAIT_TIMEOUT", error.detail)
                }
            }
            // The harness has no notification listener to give access to, so this one is asked directly.
            val match = Commands.notificationMatch(pkg)
            listOf(
                Commands.awaitNotification(match) to failed(ErrorCode.ERR_WAIT_TIMEOUT, "NO_NOTIFICATION"),
                Commands.openNotification(match) to failed(ErrorCode.ERR_NOT_FOUND),
                Commands.dismissNotification(match) to failed(ErrorCode.ERR_NOT_FOUND),
            ).forEach { (command, answer) ->
                assertEquals(pkg, explainMissingApp(command, answer.build()) { false }.error.packageName, command.opCase.name)
            }
        }

    @Test
    fun `the device is asked only when nothing was there and a package was named`(): Unit =
        runBlocking {
            val adb = Packages { false }
            AttachedHarness.with(adb) {
                val done = CommandResult.newBuilder().setDone(Done.getDefaultInstance())
                assertEquals(false, execute(Commands.tap(inApp), done).hasError())
                assertEquals(false, execute(Commands.exists(inApp), CommandResult.newBuilder().setBool(false)).bool)
                val unscoped = execute(Commands.tap(Selectors.text("Pay")), failed(ErrorCode.ERR_NOT_FOUND))
                assertEquals(ErrorCode.ERR_NOT_FOUND, unscoped.error.code)
                val several = execute(Commands.tap(inApp), failed(ErrorCode.ERR_AMBIGUOUS))
                assertEquals(ErrorCode.ERR_AMBIGUOUS, several.error.code)
                val present = execute(Commands.waitGone(inApp), failed(ErrorCode.ERR_WAIT_TIMEOUT, "STILL_PRESENT") { matchCount = 1 })
                assertEquals(ErrorCode.ERR_WAIT_TIMEOUT, present.error.code)
                assertEquals(emptyList(), adb.asked)
            }
        }

    @Test
    fun `an installed app, or an unanswered question, leaves the failure as it was`(): Unit =
        runBlocking {
            listOf<suspend (String) -> Boolean>({ true }, { error("adb failed") }, { awaitCancellation() }).forEach { answer ->
                val adb = Packages(answer)
                AttachedHarness.with(adb) {
                    val error = execute(Commands.tap(inApp), failed(ErrorCode.ERR_NOT_FOUND) { message = "no such node" }).error
                    assertEquals(ErrorCode.ERR_NOT_FOUND, error.code)
                    assertEquals("no such node", error.message)
                    assertEquals(listOf(pkg), adb.asked)
                }
            }
        }
}
