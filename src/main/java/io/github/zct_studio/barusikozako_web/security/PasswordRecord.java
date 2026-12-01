// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.security;

import java.time.Instant;

public record PasswordRecord(String algorithm, String salt, String hash, int saltBytes, int hashBytes,
                             int iterations, Instant createdAt) {

    public PasswordRecord {
        if (algorithm == null || algorithm.isBlank()) throw new IllegalArgumentException("missing algorithm");
        if (salt == null || salt.isBlank()) throw new IllegalArgumentException("missing salt");
        if (hash == null || hash.isBlank()) throw new IllegalArgumentException("missing hash");
        if (saltBytes < 16 || saltBytes > 64) throw new IllegalArgumentException("salt length out of range");
        if (hashBytes < 32 || hashBytes > 64) throw new IllegalArgumentException("hash length out of range");
        if (iterations < 600_000 || iterations > 5_000_000) {
            throw new IllegalArgumentException("iteration count out of range");
        }
        if (createdAt == null) throw new IllegalArgumentException("missing creation time");
    }
}
