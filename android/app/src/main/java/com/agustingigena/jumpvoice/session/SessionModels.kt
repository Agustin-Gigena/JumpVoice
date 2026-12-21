package com.agustingigena.jumpvoice.session

enum class LinkKind { WIFI_DIRECT, BLE_L2CAP }

enum class TriggerAction { JOIN_LAST_GROUP, CREATE_NEW_GROUP }

enum class AutoStartMode { NOTIFICATION_CONFIRMATION, HANDS_FREE }

enum class SessionPhase { DISARMED, ARMED, ACTIVE }

enum class SessionEndReason { USER_LEFT, TRIGGER_DISCONNECTED, SCO_LOST, START_FAILED }

enum class TransportState { STARTING, ACTIVE, PERMISSION_DENIED, UNAVAILABLE, STOPPED }

enum class TransportFallback { TO_BLUETOOTH, TO_INTERNET }

enum class ConnectionTransport { WIFI_DIRECT, BLE_L2CAP, INTERNET }

data class BluetoothTrigger(
    val deviceAddress: String,
    val deviceName: String,
    val enabled: Boolean = true,
    val action: TriggerAction = TriggerAction.JOIN_LAST_GROUP,
    val targetGroupId: String? = null,
    val autoStartMode: AutoStartMode = AutoStartMode.NOTIFICATION_CONFIRMATION,
)

data class ParticipantInfo(
    val nodeId: String,
    val displayName: String,
    val isLocal: Boolean,
    val isSpeaking: Boolean,
)

data class SessionStatus(
    val phase: SessionPhase = SessionPhase.DISARMED,
    val activeTriggerAddress: String? = null,
    val activeGroupId: String? = null,
    val muted: Boolean = false,
    val pendingConfirmationAddress: String? = null,
    val transportStates: Map<LinkKind, TransportState> = emptyMap(),
    val participants: List<ParticipantInfo> = emptyList(),
    val transportFallback: TransportFallback? = null,
    val internetFallbackOffer: String? = null,
    val connectedTransports: Set<ConnectionTransport> = emptySet(),
)
