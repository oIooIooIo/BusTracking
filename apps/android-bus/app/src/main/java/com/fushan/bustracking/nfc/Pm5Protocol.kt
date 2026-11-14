package com.fushan.bustracking.nfc

import java.util.Locale

/** Read-only interoperability with the CYB/TCC USB firmware supplied in this PM5. */
internal object Pm5Protocol {
    const val VENDOR_ID = 0x0483
    const val PRODUCT_ID = 0x4343
    const val HF_CARD_INFO = 0x0069
    const val LF_READ = 0x0072
    private const val MAX_PAYLOAD = 2041

    data class Frame(val command: Int, val payload: ByteArray)

    sealed interface Card {
        data class Present(val cardSn: String) : Card
        data object Absent : Card
        data object Pending : Card
    }

    fun highFrequencyRequest(): ByteArray = frame(HF_CARD_INFO, byteArrayOf())

    // Mode 0 = EM ID, frequency selector 0 = the vendor's default scan.
    // Confirmed with a 125 kHz ID card; reply frequency metadata can be 1.
    fun lowFrequencyRequest(): ByteArray = frame(LF_READ, byteArrayOf(0, 0))

    private fun frame(command: Int, payload: ByteArray): ByteArray {
        require(command == HF_CARD_INFO || command == LF_READ)
        return ByteArray(payload.size + 7).apply {
            this[0] = 0x55
            this[1] = (command ushr 8).toByte()
            this[2] = command.toByte()
            this[3] = (payload.size ushr 8).toByte()
            this[4] = payload.size.toByte()
            payload.copyInto(this, 5)
            val checksum = payload.fold(0) { value, byte -> value xor byte.unsigned() }
            this[lastIndex - 1] = (checksum xor 0xff).toByte()
            this[lastIndex] = checksum.toByte()
        }
    }

    fun highFrequencyCard(payload: ByteArray): Card {
        require(payload.size == 19) { "Unexpected NFC card-info response length" }
        if (payload[0].unsigned() == 0) return Card.Absent
        val uidLength = payload[12].unsigned()
        require(uidLength == 4 || uidLength == 7 || uidLength == 10) {
            "Unsupported NFC UID length"
        }
        return Card.Present(payload.copyOfRange(2, 2 + uidLength).toHex())
    }

    fun lowFrequencyCard(payload: ByteArray): Card {
        require(payload.size == 24) { "Unexpected 125 kHz response length" }
        require(payload[0].unsigned() == 0) {
            "Reader returned a different low-frequency card mode"
        }
        if (payload[2].unsigned() == 0) {
            return if (payload[20].unsigned() == 0) Card.Absent else Card.Pending
        }
        // Firmware returns three little-endian 32-bit words, highest word first.
        // An EM4100/4200 identifier is 40 bits; do not truncate other card formats.
        require((4..7).all { payload[it].unsigned() == 0 } &&
            (9..11).all { payload[it].unsigned() == 0 }) {
            "Unsupported low-frequency identifier width"
        }
        return Card.Present(byteArrayOf(
            payload[8], payload[15], payload[14], payload[13], payload[12],
        ).toHex())
    }

    /** USB reads may split frames, combine frames, or append zero padding. */
    class Decoder {
        private var pending = byteArrayOf()

        fun accept(bytes: ByteArray): List<Frame> {
            require(bytes.size <= 4096) { "Oversized USB packet" }
            pending += bytes
            val frames = mutableListOf<Frame>()
            while (pending.isNotEmpty()) {
                val header = pending.indexOf(0x55.toByte())
                if (header < 0) {
                    pending = byteArrayOf()
                    break
                }
                if (header > 0) pending = pending.copyOfRange(header, pending.size)
                if (pending.size < 5) break
                val payloadLength = (pending[3].unsigned() shl 8) or pending[4].unsigned()
                if (payloadLength > MAX_PAYLOAD) {
                    pending = pending.copyOfRange(1, pending.size)
                    continue
                }
                val totalLength = payloadLength + 7
                if (pending.size < totalLength) break
                val payload = pending.copyOfRange(5, 5 + payloadLength)
                val checksum = payload.fold(0) { value, byte -> value xor byte.unsigned() }
                if (pending[totalLength - 2].unsigned() == (checksum xor 0xff) &&
                    pending[totalLength - 1].unsigned() == checksum) {
                    val command = (pending[1].unsigned() shl 8) or pending[2].unsigned()
                    frames += Frame(command, payload)
                    pending = pending.copyOfRange(totalLength, pending.size)
                } else {
                    pending = pending.copyOfRange(1, pending.size)
                }
            }
            return frames
        }
    }

    private fun Byte.unsigned(): Int = toInt() and 0xff
    private fun ByteArray.toHex(): String = joinToString("") {
        String.format(Locale.ROOT, "%02X", it.unsigned())
    }
}

/** Each card may be accepted once per second, including while held on the reader. */
internal class Pm5CardLatch {
    private val acceptedAt = mutableMapOf<String, Long>()

    fun observe(card: Pm5Protocol.Card, nowMillis: Long): String? {
        if (card !is Pm5Protocol.Card.Present) return null
        acceptedAt.entries.removeAll { nowMillis - it.value >= SAME_CARD_DELAY_MS }
        if (acceptedAt.containsKey(card.cardSn)) return null
        acceptedAt[card.cardSn] = nowMillis
        return card.cardSn
    }

    companion object {
        const val SAME_CARD_DELAY_MS = 1_000L
    }
}