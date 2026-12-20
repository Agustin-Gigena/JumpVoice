package com.agustingigena.jumpvoice.data

enum class TransportPreference {
    WIFI_DIRECT,
    BLUETOOTH,
    INTERNET;

    companion object {
        fun fromStorage(value: String?): TransportPreference =
            entries.firstOrNull { it.name == value } ?: WIFI_DIRECT
    }
}
