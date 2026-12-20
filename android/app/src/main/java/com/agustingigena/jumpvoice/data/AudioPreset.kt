package com.agustingigena.jumpvoice.data

enum class AudioPreset {
    LATENCY,
    BALANCED,
    QUALITY;

    companion object {
        fun fromStorage(value: String?): AudioPreset =
            entries.firstOrNull { it.name == value } ?: BALANCED
    }
}
