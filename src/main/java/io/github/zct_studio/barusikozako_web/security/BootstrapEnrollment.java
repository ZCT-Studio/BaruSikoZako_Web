// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.security;

import io.github.zct_studio.barusikozako_web.util.Tokens;

import java.time.Instant;

public final class BootstrapEnrollment {
    private final byte[] tokenDigest;
    private final Instant expiresAt;
    private boolean consumed;

    private BootstrapEnrollment(byte[] tokenDigest, Instant expiresAt) {
        this.tokenDigest = tokenDigest;
        this.expiresAt = expiresAt;
    }

    public record Issued(BootstrapEnrollment enrollment, String token) {}

    public static Issued issue(int minutes) {
        String token = Tokens.randomToken(32);
        BootstrapEnrollment enrollment = new BootstrapEnrollment(Tokens.sha256(token),
            Instant.now().plusSeconds(minutes * 60L));
        return new Issued(enrollment, token);
    }

    public synchronized boolean active() {
        return !consumed && Instant.now().isBefore(expiresAt);
    }

    public Instant expiresAt() { return expiresAt; }

    public synchronized boolean verify(String candidate) {
        if (!active() || candidate == null) return false;
        boolean match = Tokens.constantEquals(Tokens.sha256(candidate), tokenDigest);
        if (match) consumed = true;
        return match;
    }

    public synchronized void revoke() { consumed = true; }
}
