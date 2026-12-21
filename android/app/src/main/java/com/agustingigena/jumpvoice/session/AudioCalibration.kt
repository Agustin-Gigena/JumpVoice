package com.agustingigena.jumpvoice.session

import kotlin.math.roundToInt

const val AUDIO_TEST_TARGET_LEVEL_DB = -18f
private const val AUDIO_TEST_SILENCE_DB = -70f
private const val AUDIO_TEST_MIN_GAIN_DB = -24f
private const val AUDIO_TEST_MAX_GAIN_DB = 24f

/**
 * Returns the microphone gain that moves the median measured voice level to
 * the target level, rounded to 0.5 dB and clamped to the UI range. Returns
 * null when fewer than two rounds contain voice.
 */
fun computeCalibrationGainDb(roundPeakLevelsDb: List<Float>): Float? {
    val valid = roundPeakLevelsDb.filter { it.isFinite() && it > AUDIO_TEST_SILENCE_DB }
    if (valid.size < 2) return null
    val sorted = valid.sorted()
    val middle = sorted.size / 2
    val median = if (sorted.size % 2 == 1) {
        sorted[middle]
    } else {
        (sorted[middle - 1] + sorted[middle]) / 2f
    }
    val rawGain = (AUDIO_TEST_TARGET_LEVEL_DB - median)
        .coerceIn(AUDIO_TEST_MIN_GAIN_DB, AUDIO_TEST_MAX_GAIN_DB)
    return (rawGain * 2f).roundToInt() / 2f
}
