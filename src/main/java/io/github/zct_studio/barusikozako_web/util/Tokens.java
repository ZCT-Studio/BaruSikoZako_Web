// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

public final class Tokens {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private Tokens() {}

    public static byte[] random(int bytes) {
        if (bytes < 1) throw new IllegalArgumentException("byte count must be positive");
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        return value;
    }

    public static String randomToken(int bytes) {
        return URL_ENCODER.encodeToString(random(bytes));
    }

    public static String base64Url(byte[] value) {
        return URL_ENCODER.encodeToString(value);
    }

    public static byte[] fromBase64Url(String value) {
        return Base64.getUrlDecoder().decode(value);
    }

    public static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static byte[] sha256(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    public static String hex(byte[] value) {
        char[] out = new char[value.length * 2];
        for (int i = 0; i < value.length; i++) {
            out[i * 2] = HEX[(value[i] >> 4) & 0xf];
            out[i * 2 + 1] = HEX[value[i] & 0xf];
        }
        return new String(out);
    }

    public static String fingerprint(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(value));
    }

    public static boolean constantEquals(String left, String right) {
        if (left == null || right == null) return false;
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    public static boolean constantEquals(byte[] left, byte[] right) {
        return MessageDigest.isEqual(left, right);
    }

    public static void wipe(char[] secret) {
        java.util.Arrays.fill(secret, '\0');
    }
}
