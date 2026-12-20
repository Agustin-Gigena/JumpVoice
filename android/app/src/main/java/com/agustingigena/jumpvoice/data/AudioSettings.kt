package com.agustingigena.jumpvoice.data

const val MAX_EQ_BANDS = 6
const val MIN_DEVICE_BUFFER_MS = 5
const val MAX_DEVICE_BUFFER_MS = 100
const val MAX_EXTRA_LATENCY_MS = 200
const val DEFAULT_CONNECTION_ANNOUNCE_DELAY_SECONDS = 5
const val MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS = 30

data class EqBand(
    val frequencyHz: Float = 1_000f,
    val q: Float = 1f,
    val gainDb: Float = 0f,
)

fun defaultEqBands(): List<EqBand> = listOf(
    EqBand(frequencyHz = 250f, q = 1f, gainDb = 0f),
    EqBand(frequencyHz = 1_000f, q = 1f, gainDb = 0f),
    EqBand(frequencyHz = 3_000f, q = 1f, gainDb = 0f),
)

data class ChainSettings(
    val gainDb: Float = 0f,
    val noiseSuppressionEnabled: Boolean = false,
    val gateEnabled: Boolean = false,
    val gateThresholdDb: Float = -45f,
    val gateAttackMs: Float = 2f,
    val gateReleaseMs: Float = 100f,
    val eqEnabled: Boolean = true,
    val eqBands: List<EqBand> = defaultEqBands(),
    val compressorEnabled: Boolean = false,
    val compressorThresholdDb: Float = -18f,
    val compressorRatio: Float = 3f,
    val compressorAttackMs: Float = 10f,
    val compressorReleaseMs: Float = 120f,
    val compressorMakeupDb: Float = 0f,
    val limiterEnabled: Boolean = true,
    val limiterCeilingDb: Float = -1f,
    val limiterReleaseMs: Float = 50f,
)

data class AudioSettings(
    val extraLatencyMs: Int = 0,
    val connectionAnnounceDelaySeconds: Int = DEFAULT_CONNECTION_ANNOUNCE_DELAY_SECONDS,
    val micChain: ChainSettings = ChainSettings(),
    val playbackChain: ChainSettings = ChainSettings(),
)
