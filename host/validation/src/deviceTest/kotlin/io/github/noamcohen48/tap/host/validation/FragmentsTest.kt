package io.github.noamcohen48.tap.host.validation

import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.Selector
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.ErrorDetail
import io.github.noamcohen48.tap.protocol.Selectors
import io.github.noamcohen48.tap.protocol.detail
import io.github.noamcohen48.tap.protocol.errorCode
import io.github.noamcohen48.tap.protocol.ok
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Which page of a single-activity app is on top, by `reachable` on each page's own title. The
 * activity's bottom bar is reachable throughout, so it names the activity and never a page. A page
 * under another one opened with `add()` is reachable exactly when touches fall through to it; the
 * fixture's click count proves it. A pager's neighbour, loaded but off screen, is not.
 */
@DeviceTest
class FragmentsTest {
    @OnEachDevice
    fun `the page under another fragment is reachable only where a tap reaches it`(serial: String) =
        deviceTest(serial) { device ->
            device.withSession { session ->
                val client = session.client
                device.wakeAndDismissKeyguard()
                device.launchFixture("FragmentsActivity")
                waitReachable(client, HOME)
                requireReachable(client, reachable = listOf(HOME, HOME_BUTTON, BAR), not = listOf(DETAILS))

                // replace(): Home's view is gone.
                open(client, "open_replace", DETAILS)
                requireReachable(client, reachable = listOf(DETAILS, BAR), not = listOf(HOME, HOME_BUTTON))
                check(!client.execute(Commands.exists(HOME)).bool) { "replace() should have removed Home" }
                back(device, client)

                // add() with a root that takes no touches: they fall through to Home.
                open(client, "open_add", DETAILS)
                requireReachable(client, reachable = listOf(DETAILS, BAR, HOME, HOME_BUTTON), not = emptyList())
                check(client.send(Commands.tap(HOME_BUTTON)).ok) { "A tap that falls through was refused" }
                awaitStatus(client, "Fragments: home=1 loaded=")
                back(device, client)

                // add() with a clickable root: Home is still in the tree, but no touch gets to it.
                open(client, "open_add_clickable", DETAILS)
                check(client.execute(Commands.exists(HOME)).bool) { "add() should have left Home in the tree" }
                requireReachable(client, reachable = listOf(DETAILS, BAR), not = listOf(HOME, HOME_BUTTON))
                val waited = client.send(Commands.waitReachable(HOME), timeoutMs = 500)
                check(waited.errorCode == ErrorCode.ERR_WAIT_TIMEOUT && waited.detail == ErrorDetail.OBSCURED) {
                    "wait_reachable on the page underneath should time out OBSCURED: $waited"
                }
                val refused = client.send(Commands.tap(HOME_BUTTON))
                check(refused.errorCode == ErrorCode.ERR_NOT_INTERACTABLE && refused.detail == ErrorDetail.OBSCURED) {
                    "Expected NOT_INTERACTABLE / OBSCURED: $refused"
                }
                delay(500)
                awaitStatus(client, "Fragments: home=1 loaded=")
                back(device, client)
            }
        }

    @OnEachDevice
    fun `only the pager's current page is reachable`(serial: String) =
        deviceTest(serial) { device ->
            device.withSession { session ->
                val client = session.client
                device.wakeAndDismissKeyguard()
                device.launchFixture("FragmentsActivity")
                waitReachable(client, HOME)
                open(client, "open_pager", PAGE_1)
                awaitStatus(client, "Fragments: home=0 loaded=1,2") // the neighbour is loaded
                requireReachable(client, reachable = listOf(PAGE_1, BAR), not = listOf(PAGE_2, HOME))
                // Both pages use one resource ID: only the current one matches it.
                check(client.execute(Commands.count(PAGER_TITLE)).count == 1) { "The off-screen page matches too" }

                check(client.send(Commands.swipe(PAGER, Direction.DIR_LEFT)).ok) { "The swipe failed" }
                waitReachable(client, PAGE_2)
                check(client.send(Commands.waitGone(PAGE_1), timeoutMs = 10_000).ok) { "The first page did not leave" }
                requireReachable(client, reachable = listOf(PAGE_2, BAR), not = listOf(PAGE_1))
            }
        }

    private suspend fun open(
        client: DriverClient,
        opener: String,
        page: Selector,
    ) {
        check(client.send(Commands.tap(id(opener))).ok) { "Tap on $opener failed" }
        waitReachable(client, page)
    }

    private suspend fun back(
        device: DeviceHarness,
        client: DriverClient,
    ) {
        device.shell("input", "keyevent", "KEYCODE_BACK")
        check(client.send(Commands.waitGone(DETAILS), timeoutMs = 10_000).ok) { "Details did not close" }
        waitReachable(client, HOME)
    }

    private suspend fun waitReachable(
        client: DriverClient,
        selector: Selector,
    ) {
        val response = client.send(Commands.waitReachable(selector), timeoutMs = 10_000)
        check(response.ok) { "Did not become reachable: $response" }
    }

    private suspend fun requireReachable(
        client: DriverClient,
        reachable: List<Selector>,
        not: List<Selector>,
    ) {
        reachable.forEach { check(client.execute(Commands.reachable(it)).bool) { "Not reachable: $it" } }
        not.forEach { check(!client.execute(Commands.reachable(it)).bool) { "Reported reachable: $it" } }
    }

    private suspend fun awaitStatus(
        client: DriverClient,
        expected: String,
    ) {
        var last: String? = null
        val reached =
            withTimeoutOrNull(10_000) {
                while (true) {
                    last = client.send(Commands.snapshot(id("fragments_status"))).takeIf { it.ok }?.result?.snapshot?.text
                    if (last == expected) break
                    delay(100)
                }
            }
        checkNotNull(reached) { "Expected \"$expected\", last read \"$last\"" }
    }

    private companion object {
        fun id(name: String): Selector = Selectors.androidResource(FIXTURE_PACKAGE, name)

        val HOME = id("home_title")
        val HOME_BUTTON = id("home_button")
        val DETAILS = id("details_title")
        val BAR = id("open_replace")
        val PAGER = id("pager")
        val PAGER_TITLE = id("pager_title")
        val PAGE_1 = Selectors.text("Page 1")
        val PAGE_2 = Selectors.text("Page 2")
    }
}
