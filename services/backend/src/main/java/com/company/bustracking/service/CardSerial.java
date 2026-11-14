package com.company.bustracking.service;

import java.math.BigInteger;
import java.util.HexFormat;

/** Reader HF UIDs are byte ordered; SEC decimal identifiers use little-endian HF values. */
public final class CardSerial {
    private CardSerial() {}

    public static String decimal(String value) {
        if(value==null || !value.matches("[0-9]{1,25}"))
            throw new IllegalArgumentException("Card serial must contain decimal digits");
        BigInteger number=new BigInteger(value);
        if(number.bitLength()>80) throw new IllegalArgumentException("Card serial exceeds the supported UID size");
        return number.toString();
    }

    public static String identity(String value,String format) {
        if("DECIMAL".equals(format)) return "NUMBER:"+decimal(value);
        if(value.matches("(?i)([0-9a-f]{8}|[0-9a-f]{10}|[0-9a-f]{14}|[0-9a-f]{20})")) {
            byte[] bytes=HexFormat.of().parseHex(value);
            if(bytes.length!=5) {
                for(int i=0;i<bytes.length/2;i++) {
                    byte swap=bytes[i];bytes[i]=bytes[bytes.length-1-i];bytes[bytes.length-1-i]=swap;
                }
            }
            return "NUMBER:"+new BigInteger(1,bytes);
        }
        return "HEX:"+value.toUpperCase(java.util.Locale.ROOT);
    }
}
