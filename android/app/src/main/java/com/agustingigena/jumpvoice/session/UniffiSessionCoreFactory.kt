package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.core.AudioPreset as FfiAudioPreset
import com.agustingigena.jumpvoice.core.AudioSettings as FfiAudioSettings
import com.agustingigena.jumpvoice.core.ChainParams as FfiChainParams
import com.agustingigena.jumpvoice.core.CompressorParams as FfiCompressorParams
import com.agustingigena.jumpvoice.core.EqBand as FfiEqBand
import com.agustingigena.jumpvoice.core.EqParams as FfiEqParams
import com.agustingigena.jumpvoice.core.GainParams as FfiGainParams
import com.agustingigena.jumpvoice.core.GateParams as FfiGateParams
import com.agustingigena.jumpvoice.core.LinkKind as FfiLinkKind
import com.agustingigena.jumpvoice.core.LimiterParams as FfiLimiterParams
import com.agustingigena.jumpvoice.core.NoiseSuppressionParams as FfiNoiseSuppressionParams
import com.agustingigena.jumpvoice.core.ParticipantInfo as FfiParticipantInfo
import com.agustingigena.jumpvoice.core.Session
import com.agustingigena.jumpvoice.core.SessionConfig
import com.agustingigena.jumpvoice.core.TransportLinkIo
import com.agustingigena.jumpvoice.core.openSession
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.AudioSettings
import com.agustingigena.jumpvoice.data.ChainSettings

class UniffiSessionCoreFactory : SessionCoreFactory {
    override fun open(config: SessionStartConfig): SessionCore {
        val session = openSession(
            SessionConfig(
                inviteCode = config.inviteCode,
                displayName = config.displayName,
                preset = config.preset.name,
                bufferMs = config.bufferMs.toUInt(),
            ),
        )
        return UniffiSessionCore(session, config)
    }
}

private class UniffiSessionCore(
    private val session: Session,
    private val startConfig: SessionStartConfig,
) : SessionCore {
    override val localNodeId: String
        get() = session.localNodeId()

    override fun discoveryTag(epochBucket: Long): ByteArray = session.discoveryTag(epochBucket)

    override fun pairingTopic(): String = session.pairingTopic()

    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long {
        val ffiKind = when (kind) {
            LinkKind.WIFI_DIRECT -> FfiLinkKind.WIFI_DIRECT
            LinkKind.BLE_L2CAP -> FfiLinkKind.BLE_L2CAP
        }
        return session.attachLink(
            ffiKind,
            remoteHint,
            object : TransportLinkIo {
                override fun write(bytes: ByteArray): Boolean = io.write(bytes)
                override fun close() = io.close()
            },
        )
    }

    override fun receive(linkId: Long, bytes: ByteArray) = session.receive(linkId, bytes)

    override fun detachLink(linkId: Long) = session.detachLink(linkId)

    override fun setMuted(muted: Boolean) = session.setMuted(muted)

    override fun participants(): List<ParticipantInfo> =
        session.participants().map { participant: FfiParticipantInfo ->
            ParticipantInfo(
                nodeId = participant.nodeId,
                displayName = participant.displayName,
                isLocal = participant.isLocal,
                isSpeaking = participant.isSpeaking,
            )
        }
    override fun startInternetOffer(): String = session.startInternetOffer()
    override fun acceptInternetOffer(offerCode: String): String = session.acceptInternetOffer(offerCode)
    override fun acceptInternetAnswer(answerCode: String) =
        session.acceptInternetAnswer(answerCode)
    override fun internetState(): String = session.internetState()
    override fun closeInternetLink(): Boolean = session.closeInternetLink()
    override fun verifiedTransports(): Set<ConnectionTransport> =
        session.verifiedLinkKinds().mapNotNull { kind ->
            when (kind) {
                FfiLinkKind.WIFI_DIRECT -> ConnectionTransport.WIFI_DIRECT
                FfiLinkKind.BLE_L2CAP -> ConnectionTransport.BLE_L2CAP
                FfiLinkKind.INTERNET -> ConnectionTransport.INTERNET
            }
        }.toSet()

    override fun updateAudioSettings(settings: AudioSettings) {
        session.updateAudioSettings(settings.toFfiSettings(startConfig.preset, startConfig.bufferMs))
    }

    override fun stop() = session.stop()
}

internal fun AudioSettings.toFfiSettings(preset: AudioPreset, bufferMs: Int): FfiAudioSettings =
    FfiAudioSettings(
        preset = when (preset) {
            AudioPreset.LATENCY -> FfiAudioPreset.LATENCY
            AudioPreset.BALANCED -> FfiAudioPreset.BALANCED
            AudioPreset.QUALITY -> FfiAudioPreset.QUALITY
        },
        deviceBufferMs = bufferMs.toUInt(),
        extraLatencyMs = extraLatencyMs.toUInt(),
        micChain = micChain.toFfi(),
        playbackChain = playbackChain.toFfi(),
    )

private fun ChainSettings.toFfi(): FfiChainParams = FfiChainParams(
    gain = FfiGainParams(gainDb = gainDb),
    noiseSuppression = FfiNoiseSuppressionParams(enabled = noiseSuppressionEnabled),
    gate = FfiGateParams(
        enabled = gateEnabled,
        thresholdDb = gateThresholdDb,
        attackMs = gateAttackMs,
        releaseMs = gateReleaseMs,
    ),
    eq = FfiEqParams(
        enabled = eqEnabled,
        bands = eqBands.map { FfiEqBand(frequencyHz = it.frequencyHz, q = it.q, gainDb = it.gainDb) },
    ),
    compressor = FfiCompressorParams(
        enabled = compressorEnabled,
        thresholdDb = compressorThresholdDb,
        ratio = compressorRatio,
        attackMs = compressorAttackMs,
        releaseMs = compressorReleaseMs,
        makeupDb = compressorMakeupDb,
    ),
    limiter = FfiLimiterParams(
        enabled = limiterEnabled,
        ceilingDb = limiterCeilingDb,
        releaseMs = limiterReleaseMs,
    ),
)
