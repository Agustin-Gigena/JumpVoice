package com.agustingigena.jumpvoice.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable

private class PairingSignalBus : PairingSignalClient {
    private val subscribers = mutableMapOf<String, MutableList<(PairingSignal) -> Unit>>()
    val published = mutableListOf<PairingSignal>()

    override fun publish(topic: String, signal: PairingSignal): Boolean {
        published += signal
        val current = subscribers[topic]?.toList().orEmpty()
        current.forEach { it(signal) }
        return true
    }

    override fun subscribe(
        topic: String,
        onOpen: () -> Unit,
        onSignal: (PairingSignal) -> Unit,
    ): Closeable {
        val list = subscribers.getOrPut(topic) { mutableListOf() }
        list += onSignal
        onOpen()
        return Closeable { list.remove(onSignal) }
    }
}

private class PairingCore(
    override val localNodeId: String,
    private val topic: String = "pairing-topic",
) : SessionCore {
    val acceptedOffers = mutableListOf<String>()
    val acceptedAnswers = mutableListOf<String>()
    var internetStateValue = "connecting"

    override fun discoveryTag(epochBucket: Long) = ByteArray(16)
    override fun pairingTopic() = topic
    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long = -1
    override fun receive(linkId: Long, bytes: ByteArray) = Unit
    override fun detachLink(linkId: Long) = Unit
    override fun setMuted(muted: Boolean) = Unit
    override fun internetState() = internetStateValue
    override fun startInternetOffer() = "offer-$localNodeId"
    override fun acceptInternetOffer(offerCode: String): String {
        acceptedOffers += offerCode
        return "answer-for-$offerCode"
    }

    override fun acceptInternetAnswer(answerCode: String) {
        acceptedAnswers += answerCode
    }

    override fun stop() = Unit
}

class InternetPairingTest {
    private val lowerId = "00000000000000000000000000000001"
    private val higherId = "00000000000000000000000000000002"

    @Test
    fun onlySessionCodeExchangesOfferAndAnswerAutomatically() {
        val bus = PairingSignalBus()
        val lower = PairingCore(lowerId)
        val higher = PairingCore(higherId)
        val lowerPairing = InternetPairing(lower, bus, "offer-lower")
        val higherPairing = InternetPairing(higher, bus, "offer-higher")

        try {
            lowerPairing.start()
            higherPairing.start()

            assertEquals(listOf("offer-lower"), higher.acceptedOffers)
            assertEquals(listOf("answer-for-offer-lower"), lower.acceptedAnswers)
            assertTrue(bus.published.any { it.kind == "offer" && it.from == lowerId })
            assertTrue(bus.published.any { it.kind == "answer" && it.from == higherId })
        } finally {
            lowerPairing.close()
            higherPairing.close()
        }
    }

    @Test
    fun repeatedOfferRepublishesAnswerWithoutReacceptingOffer() {
        val bus = PairingSignalBus()
        val lower = PairingCore(lowerId)
        val higher = PairingCore(higherId)
        val lowerPairing = InternetPairing(lower, bus, "offer-lower")
        val higherPairing = InternetPairing(higher, bus, "offer-higher")

        try {
            lowerPairing.start()
            higherPairing.start()
            bus.publish("pairing-topic", PairingSignal("offer", lowerId, "offer-lower"))

            assertEquals(1, higher.acceptedOffers.size)
            assertEquals("answer-for-offer-lower", lower.acceptedAnswers.last())
        } finally {
            lowerPairing.close()
            higherPairing.close()
        }
    }

    @Test
    fun differentSessionTopicsDoNotConnect() {
        val bus = PairingSignalBus()
        val lower = PairingCore(lowerId, topic = "topic-a")
        val higher = PairingCore(higherId, topic = "topic-b")
        val lowerPairing = InternetPairing(lower, bus, "offer-lower")
        val higherPairing = InternetPairing(higher, bus, "offer-higher")

        try {
            lowerPairing.start()
            higherPairing.start()

            assertTrue(higher.acceptedOffers.isEmpty())
            assertTrue(lower.acceptedAnswers.isEmpty())
        } finally {
            lowerPairing.close()
            higherPairing.close()
        }
    }
}
