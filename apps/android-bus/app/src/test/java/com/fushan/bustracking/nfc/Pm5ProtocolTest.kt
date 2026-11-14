package com.fushan.bustracking.nfc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Pm5ProtocolTest {
    @Test
    fun onlyReadCommandsAreSent() {
        assertArrayEquals(hex("5500690000FF00"), Pm5Protocol.highFrequencyRequest())
        assertArrayEquals(hex("55007200020000FF00"), Pm5Protocol.lowFrequencyRequest())
    }

    @Test
    fun fragmentedFramesAndUsbPaddingAreHandled() {
        val payload = hfPayload("04A1B200")
        val frame = response(Pm5Protocol.HF_CARD_INFO, payload)
        val decoder = Pm5Protocol.Decoder()
        assertTrue(decoder.accept(byteArrayOf(0, 0) + frame.copyOfRange(0, 3)).isEmpty())
        val decoded = decoder.accept(frame.copyOfRange(3, frame.size) + ByteArray(20))
        assertEquals(1, decoded.size)
        assertEquals(Pm5Protocol.HF_CARD_INFO, decoded.single().command)
        assertArrayEquals(payload, decoded.single().payload)
    }

    @Test
    fun multipleRepliesInOneUsbReadArePreserved() {
        val frames = Pm5Protocol.Decoder().accept(
            response(Pm5Protocol.HF_CARD_INFO, ByteArray(19)) +
                response(Pm5Protocol.LF_READ, ByteArray(24)),
        )
        assertEquals(listOf(Pm5Protocol.HF_CARD_INFO, Pm5Protocol.LF_READ), frames.map { it.command })
    }

    @Test
    fun badChecksumDoesNotProduceACardOrBlockTheNextFrame() {
        val good = response(Pm5Protocol.HF_CARD_INFO, hfPayload("11223344"))
        val damaged = good.clone().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        val frames = Pm5Protocol.Decoder().accept(damaged + good)
        assertEquals(1, frames.size)
        assertEquals(Pm5Protocol.Card.Present("11223344"),
            Pm5Protocol.highFrequencyCard(frames.single().payload))
    }

    @Test
    fun impossibleLengthIsDiscardedBeforeAValidFrame() {
        val frames = Pm5Protocol.Decoder().accept(
            hex("550069FFFF") + response(Pm5Protocol.HF_CARD_INFO, hfPayload("01020304")),
        )
        assertEquals(1, frames.size)
    }

    @Test
    fun fourSevenAndTenByteNfcUidsPreserveLeadingAndTrailingZeroes() {
        for (uid in listOf("00112200", "04010203040500", "00010203040506070800")) {
            assertEquals(Pm5Protocol.Card.Present(uid), Pm5Protocol.highFrequencyCard(hfPayload(uid)))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun truncatedCardInfoIsRejected() {
        Pm5Protocol.highFrequencyCard(byteArrayOf(1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidUidLengthIsRejected() {
        Pm5Protocol.highFrequencyCard(hfPayload("01020304").apply { this[12] = 11 })
    }

    @Test
    fun lowFrequencyWordsAreConvertedToTheFullFortyBitId() {
        val payload = ByteArray(24).apply {
            this[2] = 1
            this[8] = 0xAB.toByte()
            hex("78563412").copyInto(this, 12)
        }
        assertEquals(Pm5Protocol.Card.Present("AB12345678"), Pm5Protocol.lowFrequencyCard(payload))
        payload[8] = 0
        payload[12] = 0
        assertEquals(Pm5Protocol.Card.Present("0012345600"), Pm5Protocol.lowFrequencyCard(payload))
    }

    @Test
    fun lowFrequencyProgressIsNotInterpretedAsCardRemoval() {
        val payload = ByteArray(24).apply { this[20] = 1 }
        assertEquals(Pm5Protocol.Card.Pending, Pm5Protocol.lowFrequencyCard(payload))
        payload[20] = 0
        assertEquals(Pm5Protocol.Card.Absent, Pm5Protocol.lowFrequencyCard(payload))
    }

    @Test
    fun readerReportedFrequencyNeedNotEchoTheRequestedSelector() {
        // Real reader metadata with a synthetic five-byte card number.
        val payload = hex("000101000000000005000000443322115555854100000000")
        assertEquals(Pm5Protocol.Card.Present("0511223344"), Pm5Protocol.lowFrequencyCard(payload))
        payload[2] = 0
        assertEquals(Pm5Protocol.Card.Absent, Pm5Protocol.lowFrequencyCard(payload))
    }

    @Test
    fun noCardRepliesDoNotExposeTheReadersUninitializedUidBytes() {
        assertEquals(Pm5Protocol.Card.Absent, Pm5Protocol.highFrequencyCard(
            hex("00010000000000000000000000FF0120780000"),
        ))
    }

    @Test(expected = IllegalArgumentException::class)
    fun otherLowFrequencyFormatsAreNotSilentlyTruncated() {
        Pm5Protocol.lowFrequencyCard(ByteArray(24).apply { this[2] = 1; this[9] = 1 })
    }

    @Test(expected = IllegalArgumentException::class)
    fun hidFacilityAndCardNumbersAreNotMistakenForEmIds() {
        Pm5Protocol.lowFrequencyCard(ByteArray(24).apply { this[0] = 1; this[2] = 1 })
    }

    @Test
    fun heldCardIsAcceptedAgainAtOneSecond() {
        val latch = Pm5CardLatch()
        val card = Pm5Protocol.Card.Present("00112200")
        assertEquals(card.cardSn,latch.observe(card,0))
        for (time in listOf(200L,400L,600L,800L,999L)) assertNull(latch.observe(card,time))
        assertEquals(card.cardSn,latch.observe(card,1000))
        assertNull(latch.observe(card,1200))
        assertEquals(card.cardSn,latch.observe(card,2000))
    }

    @Test
    fun removingAndReinsertingCardDoesNotBypassOneSecondDelay() {
        val latch = Pm5CardLatch()
        val card = Pm5Protocol.Card.Present("00112200")
        latch.observe(card,0)
        latch.observe(Pm5Protocol.Card.Absent,200)
        latch.observe(Pm5Protocol.Card.Absent,400)
        latch.observe(Pm5Protocol.Card.Pending,500)
        assertNull(latch.observe(card,600))
        assertEquals(card.cardSn,latch.observe(card,1000))
    }

    @Test
    fun anotherCardIsImmediateButReturningToFirstCardKeepsItsCooldown() {
        val latch = Pm5CardLatch()
        val a = Pm5Protocol.Card.Present("00112200")
        val b = Pm5Protocol.Card.Present("11223344")
        assertEquals(a.cardSn,latch.observe(a,0))
        assertEquals(b.cardSn,latch.observe(b,200))
        assertNull(latch.observe(a,400))
        assertEquals(a.cardSn,latch.observe(a,1000))
    }
    private fun hfPayload(uid: String): ByteArray = ByteArray(19).apply {
        this[0] = 1
        val bytes = hex(uid)
        bytes.copyInto(this, 2)
        this[12] = bytes.size.toByte()
    }

    private fun response(command: Int, payload: ByteArray): ByteArray {
        val checksum = payload.fold(0) { value, byte -> value xor (byte.toInt() and 0xff) }
        return byteArrayOf(0x55, (command ushr 8).toByte(), command.toByte(),
            (payload.size ushr 8).toByte(), payload.size.toByte()) +
            payload + byteArrayOf((checksum xor 0xff).toByte(), checksum.toByte())
    }

    private fun hex(value: String): ByteArray = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
