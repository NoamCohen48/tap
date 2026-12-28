package io.github.noamcohen48.tap.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RuntimeRotationRestoreTest {
    private fun baseline(mode: String?) =
        StateKey.ROTATION.map { key ->
            SavedState(key, if (key == StateKey.ACCELEROMETER_ROTATION) mode else "0")
        }

    @Test
    fun `an unchanged unfrozen baseline may use readback alone`() {
        assertEquals(1, rotationReadsInsteadOfRestore(baseline("1"), false))
        assertEquals(1, rotationReadsInsteadOfRestore(baseline("1").reversed(), false))
    }

    @Test
    fun `an unchanged frozen baseline is read twice, since the disconnect locks rotation again`() {
        assertEquals(2, rotationReadsInsteadOfRestore(baseline("0"), false))
    }

    @Test
    fun `touched unknown and incomplete baselines always need full restore`() {
        assertEquals(0, rotationReadsInsteadOfRestore(baseline("1"), true))
        assertEquals(0, rotationReadsInsteadOfRestore(baseline("0"), true))
        assertEquals(0, rotationReadsInsteadOfRestore(baseline(null), false))
        assertEquals(0, rotationReadsInsteadOfRestore(baseline("unexpected"), false))
        assertEquals(0, rotationReadsInsteadOfRestore(emptyList(), false))
        assertEquals(0, rotationReadsInsteadOfRestore(baseline("1").take(2), false))
        assertEquals(0, rotationReadsInsteadOfRestore(List(3) { SavedState(StateKey.ACCELEROMETER_ROTATION, "1") }, false))
    }
}
