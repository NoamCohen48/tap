package io.github.noamcohen48.tap.driver

import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenReadsTest {
    private fun nowMs() = System.nanoTime() / 1_000_000

    @Test
    fun bothPartsAreReadInOrderAndStamped() {
        val started = nowMs()
        val order = mutableListOf<String>()
        val (picture, screen) =
            ScreenReads(::nowMs).start({ order.add("picture").let { "jpeg" } }) { order.add("screen").let { "xml" } }
        val first = picture!!.await(started + 5_000) as Read.Done
        val second = screen.await(started + 5_000) as Read.Done
        assertEquals("jpeg", first.value)
        assertEquals("xml", second.value)
        assertEquals(listOf("picture", "screen"), order)
        assertTrue(started <= first.atMs && first.atMs <= second.atMs)
    }

    @Test
    fun aFailedPartLeavesTheOther() {
        val (picture, screen) = ScreenReads(::nowMs).start<String, String>({ error("no picture") }) { "xml" }
        assertEquals("no picture", (picture!!.await(nowMs() + 5_000) as Read.Failed).error.message)
        assertEquals("xml", (screen.await(nowMs() + 5_000) as Read.Done).value)
    }

    @Test
    fun aHungReadTimesOutAndRefusesTheNextCaptureUntilItEnds() {
        val reads = ScreenReads(::nowMs)
        val hung = CountDownLatch(1)
        val (picture, screen) = reads.start({ "jpeg" }) { hung.await().let { "late" } }
        assertEquals("jpeg", (picture!!.await(nowMs() + 5_000) as Read.Done).value)
        assertEquals(Read.TimedOut, screen.await(nowMs() + 30))
        assertFalse(reads.idle)
        val (busyPicture, busyScreen) = reads.start({ "jpeg" }) { "xml" }
        assertEquals(Read.Busy, busyPicture!!.await(nowMs()))
        assertEquals(Read.Busy, busyScreen.await(nowMs()))
        hung.countDown()
        assertEquals("late", (screen.await(nowMs() + 5_000) as Read.Done).value)
        assertTrue(reads.idle)
        val (_, again) = reads.start<String, String>(null) { "xml" }
        assertEquals("xml", (again.await(nowMs() + 5_000) as Read.Done).value)
    }

    @Test
    fun theScreenOfAnotherAppIsNotRead() {
        var asked = 0
        var read = 0

        fun reads(
            packages: List<String>,
            front: () -> String?,
        ): Pair<Read<String>, Read<String>> {
            asked = 0
            read = 0
            val app = FrontApp(packages) { front().also { asked++ } }
            val (picture, screen) = ScreenReads(::nowMs).start(app.guardPicture { "jpeg".also { read++ } }, app.guard { "xml".also { read++ } })
            return picture!!.await(nowMs() + 5_000) to screen.await(nowMs() + 5_000)
        }
        val (picture, screen) = reads(listOf("com.shop")) { "com.bank" }
        assertEquals(listOf("com.bank", "com.bank"), listOf(picture, screen).map { ((it as Read.Failed).error as OtherAppInFront).packageName })
        assertEquals(2 to 0, asked to read)
        for (front in listOf<() -> String?>({ "com.shop" }, { null }, { error("the window went away") })) {
            assertEquals("xml", (reads(listOf("com.shop"), front).second as Read.Done).value)
        }
        reads(emptyList()) { "com.bank" }
        assertEquals(0 to 2, asked to read)
    }

    @Test
    fun aPictureIsDroppedWhenTheAppInFrontChangedAroundIt() {
        val error = { fronts: List<String?> ->
            val answers = fronts.iterator()
            runCatching { FrontApp(listOf("com.shop")) { answers.next() }.guardPicture { "jpeg" }() }.exceptionOrNull()
        }
        assertNull(error(listOf("com.shop", "com.shop")))
        assertEquals("com.bank", (error(listOf("com.shop", "com.bank")) as OtherAppInFront).packageName)
        assertEquals("com.bank", (error(listOf("com.bank", "com.shop")) as OtherAppInFront).packageName)
        assertEquals("The app in front is not known", error(listOf("com.shop", null))?.message)
    }

    @Test
    fun commandEndsAreFoundAndCounted() {
        val ends = CommandEnds(capacity = 3)
        for (id in 1L..4L) ends.ended(id, id * 100)
        assertNull(ends.endOf(1))
        assertEquals(200L, ends.endOf(2))
        assertEquals(2, ends.since(2))
        assertEquals(0, ends.since(4))
        assertEquals(0, ends.since(1))
    }

    @Test
    fun secureWindowsAreTheShownOnesWithTheFlag() {
        val dump =
            """
            |WINDOW MANAGER WINDOWS (dumpsys window windows)
            |  Window #0 Window{a1 u0 StatusBar}:
            |    mAttrs={(0,0)(fillx66) ty=STATUS_BAR
            |      fl=NOT_FOCUSABLE SPLIT_TOUCH HARDWARE_ACCELERATED
            |    isOnScreen=true
            |  Window #1 Window{b2 u0 app/app.LoginActivity}:
            |    mAttrs={(0,0)(fillxfill) ty=BASE_APPLICATION
            |      fl=LAYOUT_IN_SCREEN SECURE SPLIT_TOUCH
            |    isOnScreen=true
            |  Window #2 Window{c3 u0 app/app.HiddenActivity}:
            |      fl=SECURE
            |    isOnScreen=false
            |  Window #3 Window{d4 u0 old/old.Activity}:
            |    mAttrs={WM.LayoutParams{(0,0)(fillxfill) ty=1 fl=#81812100}
            |    isOnScreen=true
            |  Window #4 Window{e5 u0 plain/plain.Activity}:
            |    mAttrs={WM.LayoutParams{(0,0)(fillxfill) ty=1 fl=#81810100}
            |    isOnScreen=true
            """.trimMargin()
        assertEquals(listOf("app/app.LoginActivity", "old/old.Activity"), SecureWindows.onScreen(dump))
    }
}
