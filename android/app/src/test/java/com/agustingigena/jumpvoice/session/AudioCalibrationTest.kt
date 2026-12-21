package com.agustingigena.jumpvoice.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioCalibrationTest {
    @Test
    fun usesMedianOfThreeRoundsToReachTarget() {
        val gain = computeCalibrationGainDb(listOf(-36f, -30f, -40f))

        assertEquals(18f, gain!!, 0.001f)
    }

    @Test
    fun clampsGainToSupportedRange() {
        assertEquals(24f, computeCalibrationGainDb(listOf(-69f, -75f, -68f))!!, 0.001f)
        assertEquals(-13f, computeCalibrationGainDb(listOf(-5f, -4f, -6f))!!, 0.001f)
    }

    @Test
    fun returnsNullWhenVoiceIsMissing() {
        assertNull(computeCalibrationGainDb(listOf(-85f, -90f, -80f)))
        assertNull(computeCalibrationGainDb(listOf(-30f, -85f, -90f)))
    }
}
