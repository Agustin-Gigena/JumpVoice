package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.AudioSettings

interface LinkIo {
    /** Returns false when the transport queue is full or the link is closed; the core applies backpressure. */
    fun write(bytes: ByteArray): Boolean
    fun close()
}

interface SessionCore {
    val localNodeId: String
    /** 16-byte rotating discovery tag for the given 5-minute epoch bucket. */
    fun discoveryTag(epochBucket: Long): ByteArray
    /** Opaque topic derived from the group key; same for every member of the session. */
    fun pairingTopic(): String = ""
    fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long
    fun receive(linkId: Long, bytes: ByteArray)
    fun detachLink(linkId: Long)
    fun setMuted(muted: Boolean)
    fun participants(): List<ParticipantInfo> = emptyList()
    fun updateAudioSettings(settings: AudioSettings) = Unit
    fun startInternetOffer(): String = error("Internet links are not supported")
    fun acceptInternetOffer(offerCode: String): String = error("Internet links are not supported")
    fun acceptInternetAnswer(answerCode: String) = Unit
    fun internetState(): String = "none"
    fun closeInternetLink(): Boolean = false
    fun verifiedTransports(): Set<ConnectionTransport> = emptySet()
    fun stop()
}

data class SessionStartConfig(
    val inviteCode: String,
    val displayName: String,
    val preset: AudioPreset,
    val bufferMs: Int,
)

interface SessionCoreFactory {
    fun open(config: SessionStartConfig): SessionCore
}
