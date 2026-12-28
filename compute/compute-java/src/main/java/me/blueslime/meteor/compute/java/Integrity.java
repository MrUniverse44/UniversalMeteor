package me.blueslime.meteor.compute.java;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/** Standard SHA-256 integrity utilities. No custom crypto or authentication claims. */
public final class Integrity {
    private Integrity() {}

    public static byte[] sha256(byte[] bytes) {
        Objects.requireNonNull(bytes);
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public static String sha256Hex(byte[] bytes) {
        return HexFormat.of().formatHex(sha256(bytes));
    }

    /** Trusted expected digest must originate out-of-band. A matching hash is not a signature. */
    public static boolean matchesSha256(byte[] bytes, String expectedHex) {
        Objects.requireNonNull(expectedHex);
        if (expectedHex.length() != 64) {
            throw new IllegalArgumentException("Expected SHA-256 hex digest");
        }
        return MessageDigest.isEqual(sha256(bytes), HexFormat.of().parseHex(expectedHex));
    }
}
