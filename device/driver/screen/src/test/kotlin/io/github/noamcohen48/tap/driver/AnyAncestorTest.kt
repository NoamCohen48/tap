package io.github.noamcohen48.tap.driver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnyAncestorTest {
    private val recycled = mutableListOf<Int>()

    /** Nodes are their distance from the root, 0. */
    private fun search(
        depth: Int,
        wanted: Int,
    ) = anyAncestor(depth - 1, { node: Int -> (node - 1).takeIf { it >= 0 } }, { it == wanted }, recycled::add)

    @Test
    fun theRootIsFoundFromAnyDepth() {
        assertTrue(search(depth = 60, wanted = 0))
        assertEquals((59 downTo 0).toList(), recycled)
    }

    @Test
    fun theNearestMatchEndsTheWalk() {
        assertTrue(search(depth = 10, wanted = 8))
        assertEquals(listOf(9, 8), recycled)
    }

    @Test
    fun noMatchVisitsAndRecyclesEveryAncestorOnce() {
        assertFalse(search(depth = 5, wanted = 99))
        assertEquals(listOf(4, 3, 2, 1, 0), recycled)
    }
}
