package com.fushan.bustracking.data

import java.math.BigInteger

internal object ReaderCardNumber {
    fun matches(rawHex: String, stored: String, format: String): Boolean {
        if (format == "HEX") return rawHex.equals(stored, ignoreCase = true)
        if (format != "DECIMAL" || !stored.matches(Regex("[0-9]{1,25}"))) return false
        if (!rawHex.matches(Regex("(?i)([0-9a-f]{8}|[0-9a-f]{10}|[0-9a-f]{14}|[0-9a-f]{20})"))) return false
        val bytes = rawHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        // PM5 HF UID bytes use the SEC little-endian convention. EM IDs are already big-endian.
        if (bytes.size != 5) bytes.reverse()
        // Compare unsigned numeric values while keeping imported decimal text unchanged.
        return BigInteger(1, bytes) == BigInteger(stored)
    }
}
