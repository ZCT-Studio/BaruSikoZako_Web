// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.port;

public final class PortException extends Exception {
    private final String code;
    private final boolean retryable;

    public PortException(String code, String message, boolean retryable) {
        super(message);
        this.code = code;
        this.retryable = retryable;
    }

    public PortException(String code, String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.retryable = retryable;
    }

    public String code() { return code; }

    public boolean retryable() { return retryable; }

    public static PortException unavailable(String detail) {
        return new PortException("backend_unavailable", detail, false);
    }

    public static PortException busy(String detail) {
        return new PortException("backend_busy", detail, true);
    }

    public static PortException timeout(String detail) {
        return new PortException("backend_timeout", detail, true);
    }

    public static PortException forbidden(String detail) {
        return new PortException("backend_forbidden", detail, false);
    }

    public static PortException unsupported(String detail) {
        return new PortException("backend_unsupported", detail, false);
    }

    public static PortException invalid(String detail) {
        return new PortException("backend_rejected", detail, false);
    }

    public static PortException internal(String detail, Throwable cause) {
        return new PortException("backend_internal", detail, false, cause);
    }
}
