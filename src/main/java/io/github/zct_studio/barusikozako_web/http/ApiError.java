// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.http;

public final class ApiError extends Exception {
    private final int status;
    private final String code;

    public ApiError(int status, String code) {
        this(status, code, code, null);
    }

    public ApiError(int status, String code, String message) {
        this(status, code, message, null);
    }

    public ApiError(int status, String code, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.code = code;
    }

    public int status() { return status; }

    public String code() { return code; }

    public static ApiError badRequest(String code) { return new ApiError(400, code, code); }

    public static ApiError unauthorized() { return new ApiError(401, "unauthenticated", "Sign in required"); }

    public static ApiError forbidden(String code) { return new ApiError(403, code, code); }

    public static ApiError notFound(String code) { return new ApiError(404, code, code); }

    public static ApiError conflict(String code) { return new ApiError(409, code, code); }

    public static ApiError payloadTooLarge() { return new ApiError(413, "payload_too_large", "Request body is too large"); }

    public static ApiError tooManyRequests(long retryAfterSeconds) {
        ApiError error = new ApiError(429, "rate_limited", "Too many attempts; retry later");
        error.retryAfterSeconds = retryAfterSeconds;
        return error;
    }

    public static ApiError unavailable(String code) { return new ApiError(503, code, code); }

    public static ApiError unsupported(String code) { return new ApiError(501, code, code); }

    private long retryAfterSeconds;

    public long retryAfterSeconds() { return retryAfterSeconds; }
}
