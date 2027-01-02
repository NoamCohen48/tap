package io.github.noamcohen48.tap.driver

import org.junit.Assert.assertEquals
import org.junit.Test

class KeepShownTest {
    private val asked = mutableListOf<String>()
    private val recycled = mutableListOf<String>()

    private fun keep(
        limit: Int,
        vararg found: String,
    ) = keepShown(
        found.toList(),
        limit,
        hidden = {
            asked += it
            it.startsWith("out")
        },
        recycle = { recycled += it },
    )

    @Test
    fun aHiddenMatchDoesNotUseUpTheLimit() {
        // Taken before filtering, the two would be "out1" and "a": one match where the screen has two.
        assertEquals(listOf("a", "b"), keep(2, "out1", "a", "out2", "b"))
        assertEquals(listOf("out1", "out2"), recycled)
    }

    @Test
    fun nothingPastTheLimitIsAskedAbout() {
        assertEquals(listOf("a"), keep(1, "a", "b", "out1"))
        assertEquals(listOf("a"), asked)
        assertEquals(listOf("b", "out1"), recycled)
    }

    @Test
    fun onlyHiddenMatchesAreNoMatch() {
        assertEquals(emptyList<String>(), keep(2, "out1", "out2"))
    }
}
