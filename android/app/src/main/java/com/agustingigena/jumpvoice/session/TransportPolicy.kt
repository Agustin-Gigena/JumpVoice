package com.agustingigena.jumpvoice.session

internal object TransportPolicy {
    val ORDER = listOf(
        ConnectionTransport.WIFI_DIRECT,
        ConnectionTransport.BLE_L2CAP,
        ConnectionTransport.INTERNET,
    )

    const val INITIAL_BLE_GRACE_MS = 8_000L
    const val INITIAL_INTERNET_FALLBACK_MS = 15_000L
    const val RETRY_INTERVAL_MS = 30_000L
    const val WIFI_PROBE_MS = 8_000L
    const val BLE_PROBE_MS = 7_000L

    fun lowerThan(carrier: ConnectionTransport?): ConnectionTransport? {
        val index = carrier?.let(ORDER::indexOf) ?: -1
        return ORDER.getOrNull(index + 1)
    }

    fun higherThan(carrier: ConnectionTransport?): List<ConnectionTransport> =
        if (carrier == null) ORDER else ORDER.take(ORDER.indexOf(carrier))

    fun highest(transports: Set<ConnectionTransport>): ConnectionTransport? =
        ORDER.firstOrNull { it in transports }

    fun probeWindowMs(kind: LinkKind): Long = when (kind) {
        LinkKind.WIFI_DIRECT -> WIFI_PROBE_MS
        LinkKind.BLE_L2CAP -> BLE_PROBE_MS
    }

    fun initialDeadlineMs(transport: ConnectionTransport): Long? = when (transport) {
        ConnectionTransport.WIFI_DIRECT -> INITIAL_BLE_GRACE_MS
        ConnectionTransport.BLE_L2CAP -> INITIAL_INTERNET_FALLBACK_MS
        ConnectionTransport.INTERNET -> null
    }

    fun retryDue(elapsedMs: Long, lastProbeRoundStartMs: Long?): Boolean =
        lastProbeRoundStartMs == null || elapsedMs - lastProbeRoundStartMs >= RETRY_INTERVAL_MS
}
