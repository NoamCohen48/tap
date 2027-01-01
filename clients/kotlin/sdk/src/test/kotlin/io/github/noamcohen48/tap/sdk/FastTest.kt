package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Done
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** `fast` on every call that it makes quicker, and off unless it is asked for. */
class FastTest : TapClientFixture() {
    private val sent = CopyOnWriteArrayList<Command>()

    /** Runs [call] with and without `fast`, and expects at least one command that says so each time. */
    private suspend fun check(name: String, call: suspend (Boolean) -> Unit) {
        for (fast in listOf(false, true)) {
            sent.clear()
            call(fast)
            assertEquals(setOf(fast), sent.map { it.fast }.toSet(), name)
        }
    }

    private fun record() {
        fakeDevices.executeResponder = { request ->
            sent += request.command
            when (request.command.opCase) {
                Command.OpCase.EXISTS -> CommandResult.newBuilder().setBool(true).build()
                Command.OpCase.TAP, Command.OpCase.TYPE_TEXT, Command.OpCase.SCROLL, Command.OpCase.PRESS_KEY ->
                    CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build()
                else -> null
            }
        }
    }

    @Test
    fun `element calls`() = runBlocking<Unit> {
        withDevice { device ->
            record()
            val list = device.screen.element(res("list"))
            check("exists") { list.exists(fast = it) }
            check("count") { list.count(fast = it) }
            check("isReachable") { list.isReachable(fast = it) }
            check("snapshot") { list.snapshot(fast = it) }
            check("text") { list.text(fast = it) }
            check("isEnabled") { list.isEnabled(fast = it) }
            check("isChecked") { list.isChecked(fast = it) }
            check("tap") { list.tap(fast = it) }
            check("counted tap") { list.tap(2, fast = it) }
            check("tripleTap") { list.tripleTap(fast = it) }
            check("longTap") { list.longTap(fast = it) }
            check("timed longTap") { list.longTap(duration = 5.milliseconds, fast = it) }
            check("doubleTap") { list.doubleTap(fast = it) }
            check("tapOutsidePanel") { list.tapOutsidePanel(fast = it) }
            check("imeAction") { list.imeAction(fast = it) }
            check("performAction") { list.performAction(StandardAction.EXPAND, fast = it) }
            check("performCustomAction") { list.performCustomAction("Archive", fast = it) }
            check("setProgress") { list.setProgress(1f, fast = it) }
            check("dragTo") { list.dragTo(res("other"), fast = it) }
            check("pinchOpen") { list.pinchOpen(fast = it) }
            check("pinchClose") { list.pinchClose(fast = it) }
            check("fling") { list.fling(Direction.DOWN, fast = it) }
            check("setText") { list.setText("new", fast = it) }
            check("typeText") { list.typeText("new", fast = it) }
            check("clearText") { list.clearText(fast = it) }
            check("swipe") { list.swipe(Direction.UP, fast = it) }
            check("scroll") { list.scroll(Direction.DOWN, fast = it) }
            check("scan") { list.scan(res("row"), { row -> row.bounds }, maxScrolls = 1, maxItems = 9, timeout = 5.seconds, fast = it) }
            check("scrollUntil") { list.scrollUntil(res("other"), fast = it) }
        }
    }

    @Test
    fun `waits, collections and device calls`() = runBlocking<Unit> {
        withDevice { device ->
            record()
            check("screen wait") { device.screen.await(res("other"), fast = it).visible() }
            check("app wait") { device.app("com.example").await(res("other"), fast = it).gone() }
            check("stable element wait") { device.screen.element(res("other")).await(fast = it).stableFor(10.milliseconds).enabled() }
            check("snapshots") { device.screen.elements(res("other")).snapshots(fast = it) }
            check("texts") { device.screen.elements(res("other")).texts(fast = it) }
            check("pressBack") { device.pressBack(fast = it) }
            check("pressHome") { device.pressHome(fast = it) }
            check("pressKey") { device.pressKey(Keys.ENTER, fast = it) }
            check("longPressKey") { device.longPressKey(Keys.ENTER, fast = it) }
            check("typeText") { device.typeText("new", fast = it) }
            check("hideKeyboard") { device.hideKeyboard(fast = it) }
            check("awaitPermissionPrompt") { device.awaitPermissionPrompt(fast = it) }
            check("choosePermission") { device.choosePermission(PermissionChoice.ALLOW, fast = it) }
        }
    }
}
