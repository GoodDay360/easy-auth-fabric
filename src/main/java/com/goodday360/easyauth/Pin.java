package com.goodday360.easyauth;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/** PIN rules and the salted, iterated hash stored for one. */
public final class Pin {
    public static final int MIN_LEN = 6;
    public static final int MAX_LEN = 16;
    public static final int ITERATIONS = 1;
    public static final int MAX_ITERATIONS = 4_000;

    private static final byte[] PREFIX = "easy_auth pin v1\0".getBytes(StandardCharsets.UTF_8);

    private Pin() {}

    /** Whether {@code pin} is a PIN this mod accepts: 6 to 16 printable ASCII characters. */
    public static boolean valid(String pin) {
        if (pin == null) {
            return false;
        }
        byte[] bytes = pin.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_LEN || bytes.length > MAX_LEN) {
            return false;
        }
        for (byte b : bytes) {
            if (b < 0x20 || b > 0x7e) {
                return false;
            }
        }
        return true;
    }

    /**
     * The stored value for {@code pin}: SHA-256, salted and repeated {@code iterations} times.
     * The construction matches the Horizon version byte for byte.
     */
    public static byte[] derive(String pin, byte[] salt, int iterations) {
        int rounds = Math.max(1, Math.min(iterations, MAX_ITERATIONS));
        byte[] pinBytes = pin.getBytes(StandardCharsets.UTF_8);
        MessageDigest digest = sha256();
        digest.update(PREFIX);
        digest.update(salt);
        digest.update(pinBytes);
        byte[] result = digest.digest();

        for (int round = 0; round < rounds; round++) {
            digest.reset();
            digest.update(result);
            digest.update(salt);
            digest.update(ByteBuffer.allocate(4).putInt(round).array());
            digest.update(pinBytes);
            result = digest.digest();
        }
        return result;
    }

    /** Constant-time equality for two digests. */
    public static boolean sameDigest(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) {
            return false;
        }
        return MessageDigest.isEqual(a, b);
    }

    /** A fresh 16-byte salt derived from UUID, server clock and counter. */
    public static byte[] newSalt(UUID uuid, long clock, long counter) {
        long state = uuid.getLeastSignificantBits()
                ^ Long.rotateLeft(uuid.getMostSignificantBits(), 29)
                ^ Long.rotateLeft(clock, 17)
                ^ (counter * 0x9e3779b97f4a7c15L);
        byte[] salt = new byte[16];
        for (int offset = 0; offset < salt.length; offset += 8) {
            state = splitMix64(state);
            int len = Math.min(8, salt.length - offset);
            for (int i = 0; i < len; i++) {
                salt[offset + i] = (byte) (state >>> (8 * i));
            }
        }
        return salt;
    }

    private static long splitMix64(long value) {
        value += 0x9e3779b97f4a7c15L;
        long z = value;
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    public static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            out.append(digits[(b >>> 4) & 0x0f]).append(digits[b & 0x0f]);
        }
        return out.toString();
    }

    /** Decodes hex, or returns null for odd length, non-hex, or input over {@code limit} bytes. */
    public static byte[] unhex(String text, int limit) {
        if (text == null || text.length() % 2 != 0 || text.length() / 2 > limit) {
            return null;
        }
        byte[] out = new byte[text.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int high = nibble(text.charAt(i * 2));
            int low = nibble(text.charAt(i * 2 + 1));
            if (high < 0 || low < 0) {
                return null;
            }
            out[i] = (byte) ((high << 4) | low);
        }
        return out;
    }

    private static int nibble(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    public static String uuidHex(UUID uuid) {
        return String.format("%016x%016x", uuid.getMostSignificantBits(), uuid.getLeastSignificantBits());
    }

    public static UUID parseUuid(String text) {
        if (text == null || text.length() != 32) {
            return null;
        }
        try {
            long most = Long.parseUnsignedLong(text.substring(0, 16), 16);
            long least = Long.parseUnsignedLong(text.substring(16), 16);
            return new UUID(most, least);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
