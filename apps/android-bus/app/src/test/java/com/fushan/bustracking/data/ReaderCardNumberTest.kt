package com.fushan.bustracking.data

import org.junit.Assert.*
import org.junit.Test

class ReaderCardNumberTest {
    @Test fun secCardUsesUnsignedLittleEndianUid() {
        assertTrue(ReaderCardNumber.matches("B269EF4D","1307535794","DECIMAL"))
        assertFalse(ReaderCardNumber.matches("B269EF4D","2993286989","DECIMAL"))
        assertTrue(ReaderCardNumber.matches("FFFFFFFF","4294967295","DECIMAL"))
        assertTrue(ReaderCardNumber.matches("01000000","0001","DECIMAL"))
    }
    @Test fun emIdAndLegacyHexRetainTheirEncoding() {
        assertTrue(ReaderCardNumber.matches("0000000001","1","DECIMAL"))
        assertTrue(ReaderCardNumber.matches("B269EF4D","b269ef4d","HEX"))
        assertFalse(ReaderCardNumber.matches("B269EF4D","1307535794","HEX"))
        assertFalse(ReaderCardNumber.matches("123","291","DECIMAL"))
        assertFalse(ReaderCardNumber.matches("B269EF4D","BAD","DECIMAL"))
    }
}
