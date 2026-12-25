package io.github.noamcohen48.tap.host.validation

import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.PinchDirection
import io.github.noamcohen48.tap.api.v1.Selector
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Selectors
import io.github.noamcohen48.tap.protocol.errorCode
import io.github.noamcohen48.tap.protocol.ok
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * Gestures on an element of another display reach the app there and not the default display. The
 * second display is a virtual one of the fixture's (`SecondDisplayActivity`), which also says why
 * it is not Android's simulated one. A drag between the two displays is refused before any input. Below API 30
 * Android does not list the windows of other displays, so there is nothing to test.
 */
@DeviceTest
class SecondDisplayGestureTest {
    @OnEachDevice
    fun `gestures on a second display reach the app there`(serial: String) =
        withSecondDisplay(serial) { device, client, display ->
            device.launchFixture("TimedTouchActivity", "--display", "0")
            device.launchFixture("GestureActivity", "--display", "$display", "--activity-multiple-task")
            client.awaitVisible(id("timed_touch_target"))
            client.awaitVisible(id("double_tap_target"))

            for ((source, destination) in listOf("timed_touch_target" to "drop_target", "drag_source" to "timed_touch_target")) {
                val across = client.send(Commands.drag(id(source), id(destination)), timeoutMs = 10_000)
                check(across.errorCode == ErrorCode.ERR_UNSUPPORTED) { "A drag across displays should be refused: $across" }
            }
            check(client.text("drag_status") == "Not dragged") { "A refused drag pressed its source" }

            val doubleTap = client.send(Commands.doubleTap(id("double_tap_target")))
            check(doubleTap.ok) { "Double tap failed: $doubleTap" }
            check(doubleTap.tapContactsCount == 0) { "A touch on another display was reported for the default one: $doubleTap" }
            client.awaitVisible(Selectors.text("Double taps: 1"))
            val drag = client.send(Commands.drag(id("drag_source"), id("drop_target")), timeoutMs = 10_000)
            check(drag.ok) { "Drag failed: $drag" }
            client.awaitVisible(Selectors.text("Dropped Card"))
            val pinch = client.send(Commands.pinch(id("pinch_target"), PinchDirection.PINCH_OPEN), timeoutMs = 10_000)
            check(pinch.ok) { "Pinch failed: $pinch" }
            client.awaitVisible(Selectors.text("Zoomed in"))

            check(client.text("touch_count") == "Taps: 0") { "A gesture touched the default display: ${client.text("touch_count")}" }
            report("second-display", serial, "display" to display, "double_tap" to "ok", "drag" to "ok", "pinch" to "ok")
        }

    @OnEachDevice
    fun `taps and presses on a second display reach the app there`(serial: String) =
        withSecondDisplay(serial) { device, client, display ->
            device.launchFixture("GestureActivity", "--display", "0")
            device.launchFixture("TimedTouchActivity", "--display", "$display", "--activity-multiple-task")
            val target = id("timed_touch_target")
            client.awaitVisible(target)
            client.awaitVisible(id("double_tap_status"))

            check(client.send(Commands.tap(target)).ok)
            client.awaitVisible(Selectors.text("Taps: 1"))
            check(client.send(Commands.longTap(target), timeoutMs = 5_000).ok)
            client.awaitVisible(Selectors.text("Taps: 2"))
            check(client.send(Commands.multiTap(target, 3), timeoutMs = 5_000).ok)
            client.awaitVisible(Selectors.text("Taps: 5"))
            check(client.send(Commands.hold(target, 1_200), timeoutMs = 5_000).ok)
            client.awaitVisible(Selectors.text("Taps: 6"))
            val held = client.text("touch_duration").removePrefix("Held: ").removeSuffix(" ms").toLong()
            check(held in 1_200..3_000) { "The app observed a $held ms press, expected about 1200 ms" }

            check(client.text("double_tap_status") == "No taps") { "A tap touched the default display" }
            report("second-display", serial, "display" to display, "taps" to "ok", "held_ms" to held)
        }

    @OnEachDevice
    fun `swipes, scrolls and flings on a second display move the list there`(serial: String) =
        withSecondDisplay(serial) { device, client, display ->
            device.launchFixture("GestureActivity", "--display", "0")
            device.launchFixture("ViewListActivity", "--display", "$display", "--activity-multiple-task")
            val list = id("view_list")
            val first = Selectors.text("View item 1")
            client.awaitVisible(first)
            check(client.send(Commands.scroll(list, Direction.DIR_DOWN), timeoutMs = 10_000).ok)
            check(client.send(Commands.waitGone(first), timeoutMs = 5_000).ok) { "The scroll did not move the list" }
            check(client.send(Commands.swipe(list, Direction.DIR_DOWN), timeoutMs = 10_000).ok)
            client.awaitVisible(first)
            check(client.send(Commands.fling(list, Direction.DIR_DOWN), timeoutMs = 10_000).ok)
            check(client.send(Commands.waitGone(first), timeoutMs = 5_000).ok) { "The fling did not move the list" }
            check(client.text("double_tap_status") == "No taps") { "A gesture touched the default display" }
            report("second-display", serial, "display" to display, "scroll" to "ok", "swipe" to "ok", "fling" to "ok")
        }

    private fun withSecondDisplay(
        serial: String,
        block: suspend (DeviceHarness, DriverClient, Int) -> Unit,
    ) = deviceTest(serial) { device ->
        assumeTrue(device.apiLevel >= 30, "Android lists the windows of other displays from API 30")
        device.wakeAndDismissKeyguard()
        try {
            device.withSession { session ->
                device.launchFixture("SecondDisplayActivity")
                session.client.awaitVisible(id("second_display_id"))
                block(device, session.client, session.client.text("second_display_id").toInt())
            }
        } finally {
            // The display goes with its process.
            device.forceStopFixture()
        }
    }

    private suspend fun DriverClient.awaitVisible(selector: Selector) {
        val visible = send(Commands.waitVisible(selector), timeoutMs = 10_000)
        check(visible.ok) { "Did not appear: $visible" }
    }

    private suspend fun DriverClient.text(name: String): String = execute(Commands.snapshot(id(name))).snapshot.text

    private fun id(name: String) = Selectors.androidResource(FIXTURE_PACKAGE, name)
}
