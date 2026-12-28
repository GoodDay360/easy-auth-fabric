package com.goodday360.easyauth;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class PinTest {
    @Test
    void rulesAreSixToSixteenPrintableAscii() {
        assertFalse(Pin.valid(""));
        assertFalse(Pin.valid("12345"));
        assertTrue(Pin.valid("123456"));
        assertTrue(Pin.valid("1234567890123456"));
        assertFalse(Pin.valid("12345678901234567"));
        assertTrue(Pin.valid(" ~!@#$%^&*()_+{}"));
        assertFalse(Pin.valid("abcdef\n"));
        assertFalse(Pin.valid("pässword"));
        assertFalse(Pin.valid("abcdef\t"));
    }

    @Test
    void samePinAndSaltGiveSameDigest() {
        byte[] salt = Pin.newSalt(UUID.fromString("00000000-0000-0000-0000-000000000007"), 11, 13);
        assertArrayEquals(Pin.derive("correct horse", salt, 20), Pin.derive("correct horse", salt, 20));
        assertFalse(Pin.sameDigest(Pin.derive("correct horse", salt, 20), Pin.derive("correct horsE", salt, 20)));
    }

    @Test
    void differentSaltGivesDifferentDigest() {
        byte[] a = Pin.derive("123456", Pin.newSalt(UUID.randomUUID(), 1, 3), 20);
        byte[] b = Pin.derive("123456", Pin.newSalt(UUID.randomUUID(), 1, 4), 20);
        assertFalse(Pin.sameDigest(a, b));
    }

    @Test
    void saltsDifferByUuidClockAndCounter() {
        UUID id = UUID.fromString("00000000-0000-0000-0000-000000000001");
        assertFalse(java.util.Arrays.equals(Pin.newSalt(id, 2, 3), Pin.newSalt(UUID.randomUUID(), 2, 3)));
        assertFalse(java.util.Arrays.equals(Pin.newSalt(id, 2, 3), Pin.newSalt(id, 3, 3)));
        assertFalse(java.util.Arrays.equals(Pin.newSalt(id, 2, 3), Pin.newSalt(id, 2, 4)));
    }

    @Test
    void hexRoundTrips() {
        byte[] bytes = {0, 1, 15, 16, 127, (byte) 128, (byte) 254, (byte) 255};
        assertEquals("00010f107f80feff", Pin.hex(bytes));
        assertArrayEquals(bytes, Pin.unhex(Pin.hex(bytes), 8));
        assertNull(Pin.unhex("0", 8));
        assertNull(Pin.unhex("zz", 8));
        assertNull(Pin.unhex("0001", 1));
    }

    @Test
    void uuidHexRoundTrips() {
        UUID id = UUID.fromString("12345678-9abc-def0-1234-56789abcdef0");
        assertEquals("123456789abcdef0123456789abcdef0", Pin.uuidHex(id));
        assertEquals(id, Pin.parseUuid(Pin.uuidHex(id)));
        assertNull(Pin.parseUuid("xyz"));
    }
}
