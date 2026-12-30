package com.mooddsu.app

import com.mooddsu.app.core.SpaceGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceGuardTest {

    private val gib = 1024L * 1024L * 1024L

    @Test
    fun allowsWhenExactlyReserveRemains() {
        val result = SpaceGuard.evaluateSpace(
            availableBytes = 27L * gib,
            requiredBytes = 12L * gib,
        )
        assertTrue(result.allowed)
        assertEquals(15L * gib, result.remainingAfterBytes)
    }

    @Test
    fun blocksWhenBelowFifteenGigReserve() {
        val result = SpaceGuard.evaluateSpace(
            availableBytes = 26L * gib,
            requiredBytes = 12L * gib,
        )
        assertFalse(result.allowed)
        assertTrue(result.message.contains("15 GB reserve"))
    }
}
