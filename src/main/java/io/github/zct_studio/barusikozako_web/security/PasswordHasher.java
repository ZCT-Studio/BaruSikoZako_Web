// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.security;

import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.util.Tokens;

import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Arrays;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

public final class PasswordHasher {

    public static final class HashException extends Exception {
        public HashException(String message, Throwable cause) { super(message, cause); }
    }

    private final SecretKeyFactory factory;

    public PasswordHasher(String algorithm) {
        try {
            this.factory = SecretKeyFactory.getInstance(algorithm);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("PBKDF2 algorithm unavailable: " + algorithm, e);
        }
    }

    public PasswordRecord hash(char[] password, Config.Password parameters) {
        byte[] salt = Tokens.random(parameters.saltBytes());
        byte[] derived = derive(password, salt, parameters.algorithm(), parameters.iterations(), parameters.hashBytes());
        try {
            return new PasswordRecord(parameters.algorithm(), Tokens.base64Url(salt), Tokens.base64Url(derived),
                parameters.saltBytes(), parameters.hashBytes(), parameters.iterations(), Instant.now());
        } finally {
            Arrays.fill(derived, (byte) 0);
        }
    }

    public boolean verify(char[] password, PasswordRecord record) {
        byte[] salt = Tokens.fromBase64Url(record.salt());
        byte[] expected = Tokens.fromBase64Url(record.hash());
        byte[] actual = derive(password, salt, record.algorithm(), record.iterations(), record.hashBytes());
        try {
            return Tokens.constantEquals(actual, expected);
        } finally {
            Arrays.fill(actual, (byte) 0);
        }
    }

    public boolean dummyVerify(char[] password, Config.Password parameters) {
        byte[] salt = new byte[parameters.saltBytes()];
        Arrays.fill(salt, (byte) 0x5a);
        byte[] actual = derive(password, salt, parameters.algorithm(), parameters.iterations(), parameters.hashBytes());
        Arrays.fill(actual, (byte) 0);
        return false;
    }

    private byte[] derive(char[] password, byte[] salt, String algorithm, int iterations, int bytes) {
        if (!factory.getAlgorithm().equalsIgnoreCase(algorithm)) {
            throw new IllegalStateException("record uses " + algorithm + " but hasher is " + factory.getAlgorithm());
        }
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, bytes * 8);
        try {
            byte[] full = factory.generateSecret(spec).getEncoded();
            return Arrays.copyOf(full, bytes);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 derivation failed", e);
        } finally {
            spec.clearPassword();
        }
    }
}
