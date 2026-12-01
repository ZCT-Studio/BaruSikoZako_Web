// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.security;

import io.github.zct_studio.barusikozako_web.config.Bounds;

import java.util.Locale;
import java.util.Set;

public final class PasswordPolicy {
    private static final Set<String> WEAK = Set.of(
        "password", "password1", "password123", "passw0rd", "123456789012", "1234567890123",
        "qwertyuiop", "qwerty123456", "administrator", "letmein12345", "iloveyou1234",
        "barusikozako_web", "barusikozako_web123", "minecraft123", "minecraft1234", "changeme1234",
        "adminadmin12", "rootrootroot", "111111111111", "000000000000"); // 你确定用这样的密码吗

    public enum Violation {
        EMPTY, TOO_SHORT, TOO_LONG, TOO_SIMPLE, SAME_AS_USERNAME, COMMON;

        public String code() { return "password_" + name().toLowerCase(Locale.ROOT); }
    }

    private PasswordPolicy() {}

    public static Violation check(String username, char[] password) {
        if (password == null || password.length == 0) return Violation.EMPTY;
        if (password.length < Bounds.PASSWORD_MIN_LENGTH) return Violation.TOO_SHORT;
        if (password.length > Bounds.PASSWORD_MAX_LENGTH) return Violation.TOO_LONG;
        String value = new String(password);
        String lower = value.toLowerCase(Locale.ROOT);
        if (WEAK.contains(lower)) return Violation.COMMON;
        if (username != null && lower.equals(username.toLowerCase(Locale.ROOT))) return Violation.SAME_AS_USERNAME;
        int classes = 0;
        boolean lowerCase = false, upperCase = false, digit = false, other = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isLowerCase(c)) lowerCase = true;
            else if (Character.isUpperCase(c)) upperCase = true;
            else if (Character.isDigit(c)) digit = true;
            else other = true;
        }
        if (lowerCase) classes++;
        if (upperCase) classes++;
        if (digit) classes++;
        if (other) classes++;
        if (classes < 3) return Violation.TOO_SIMPLE;
        return null;
    }
}
