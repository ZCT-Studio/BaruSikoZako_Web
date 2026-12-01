// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.security.PasswordHasher;
import io.github.zct_studio.barusikozako_web.security.PasswordPolicy;
import io.github.zct_studio.barusikozako_web.security.PasswordRecord;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordTest {
    private static final Config.Password PARAMETERS =
        new Config.Password("PBKDF2WithHmacSHA256", 16, 32, 600_000);

    @Test
    void hashVerifiesAndStoresItsOwnParameters() {
        PasswordHasher hasher = new PasswordHasher(PARAMETERS.algorithm());
        PasswordRecord record = hasher.hash("CorrectHorse-Battery-9".toCharArray(), PARAMETERS);
        assertEquals(600_000, record.iterations());
        assertEquals(16, record.saltBytes());
        assertEquals(32, record.hashBytes());
        assertEquals("PBKDF2WithHmacSHA256", record.algorithm());
        assertTrue(hasher.verify("CorrectHorse-Battery-9".toCharArray(), record));
        assertFalse(hasher.verify("wrong-password".toCharArray(), record));
    }

    @Test
    void saltIsUniquePerRecord() {
        PasswordHasher hasher = new PasswordHasher(PARAMETERS.algorithm());
        PasswordRecord first = hasher.hash("CorrectHorse-Battery-9".toCharArray(), PARAMETERS);
        PasswordRecord second = hasher.hash("CorrectHorse-Battery-9".toCharArray(), PARAMETERS);
        assertNotEquals(first.salt(), second.salt());
        assertNotEquals(first.hash(), second.hash());
    }

    @Test
    void raisingConfiguredIterationsKeepsOldPasswordsValid() {
        PasswordHasher hasher = new PasswordHasher(PARAMETERS.algorithm());
        PasswordRecord old = hasher.hash("CorrectHorse-Battery-9".toCharArray(), PARAMETERS);
        Config.Password stronger = new Config.Password("PBKDF2WithHmacSHA256", 32, 64, 900_000);
        PasswordRecord fresh = hasher.hash("CorrectHorse-Battery-9".toCharArray(), stronger);
        // Verification uses the parameters recorded with each hash, not the current config.
        assertTrue(hasher.verify("CorrectHorse-Battery-9".toCharArray(), old));
        assertTrue(hasher.verify("CorrectHorse-Battery-9".toCharArray(), fresh));
        assertEquals(600_000, old.iterations());
        assertEquals(900_000, fresh.iterations());
        assertEquals(32, fresh.saltBytes());
        assertEquals(64, fresh.hashBytes());
    }

    @Test
    void dummyVerificationNeverMatches() {
        PasswordHasher hasher = new PasswordHasher(PARAMETERS.algorithm());
        assertFalse(hasher.dummyVerify("anything".toCharArray(), PARAMETERS));
    }

    @Test
    void policyRejectsWeakPasswords() {
        assertEquals(PasswordPolicy.Violation.EMPTY, PasswordPolicy.check("admin", new char[0]));
        assertEquals(PasswordPolicy.Violation.TOO_SHORT, PasswordPolicy.check("admin", "short".toCharArray()));
        assertEquals(PasswordPolicy.Violation.TOO_LONG,
            PasswordPolicy.check("admin", "A1" .repeat(200).toCharArray()));
        assertEquals(PasswordPolicy.Violation.COMMON,
            PasswordPolicy.check("admin", "123456789012".toCharArray()));
        assertEquals(PasswordPolicy.Violation.SAME_AS_USERNAME,
            PasswordPolicy.check("ZakoOperator", "zakooperator".toCharArray()));
        assertEquals(PasswordPolicy.Violation.TOO_SIMPLE,
            PasswordPolicy.check("admin", "aaaaaaaaaaaaa".toCharArray()));
        assertEquals(PasswordPolicy.Violation.TOO_SIMPLE,
            PasswordPolicy.check("admin", "correct horse battery".toCharArray()));
        assertNull(PasswordPolicy.check("admin", "CorrectHorse-Battery-9".toCharArray()));
        assertNull(PasswordPolicy.check("admin", "abcABC123456".toCharArray()));
    }
}
