package com.impel.touchlock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The documented design language is a contract, so pin it down in a test. */
class DesignTest {
    @Test
    fun blackCanvasAndSingleAmberAccent() {
        assertEquals(0xFF000000.toInt(), Design.BG)
        assertEquals(0xFFF5C46B.toInt(), Design.AMBER)
        assertEquals(0xFF3D2A0B.toInt(), Design.ON_AMBER)
    }

    @Test
    fun pillStatesAreDistinguishable() {
        assertTrue(Design.PILL_BG != Design.PILL_BG_LOCKED)
        assertEquals(0xFF1A1611.toInt(), Design.PILL_BG_LOCKED)
    }
}
