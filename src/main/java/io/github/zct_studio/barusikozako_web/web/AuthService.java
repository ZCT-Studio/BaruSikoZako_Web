// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.web;

import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.http.ApiError;
import io.github.zct_studio.barusikozako_web.security.BootstrapEnrollment;
import io.github.zct_studio.barusikozako_web.security.PasswordHasher;
import io.github.zct_studio.barusikozako_web.security.PasswordPolicy;
import io.github.zct_studio.barusikozako_web.security.PasswordRecord;
import io.github.zct_studio.barusikozako_web.security.RateLimiter;
import io.github.zct_studio.barusikozako_web.security.Role;
import io.github.zct_studio.barusikozako_web.security.SessionStore;
import io.github.zct_studio.barusikozako_web.security.UserStore;
import io.github.zct_studio.barusikozako_web.util.Log;

import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

public final class AuthService {
    public static final String COOKIE = "barusikozako_web_session";

    public record Login(String token, SessionStore.Session session) {}

    private final Config config;
    private final UserStore users;
    private final SessionStore sessions;
    private final RateLimiter limiter;
    private final PasswordHasher hasher;
    private final AtomicReference<BootstrapEnrollment> enrollment = new AtomicReference<>();

    private final boolean tokenRequired;

    public AuthService(Config config, UserStore users, SessionStore sessions, RateLimiter limiter,
                       PasswordHasher hasher) {
        this.config = config;
        this.users = users;
        this.sessions = sessions;
        this.limiter = limiter;
        this.hasher = hasher;
        this.tokenRequired = config.authentication().enrollmentTokenRequired();
    }

    public Optional<BootstrapEnrollment.Issued> prepareEnrollment() {
        if (!users.isEmpty()) return Optional.empty();
        BootstrapEnrollment.Issued issued = BootstrapEnrollment.issue(config.authentication().bootstrapTokenMinutes());
        enrollment.set(issued.enrollment());
        // Without a token gate the window is still time limited, but there is no secret to print.
        return tokenRequired ? Optional.of(issued) : Optional.empty();
    }

    public boolean enrollmentTokenRequired() {
        return tokenRequired;
    }

    public boolean bootstrapRequired() {
        return users.isEmpty();
    }

    public BootstrapEnrollment enrollment() {
        return enrollment.get();
    }

    public Login login(String remoteAddress, String username, char[] password) throws ApiError {
        String name = normalise(username);
        if (name == null) throw new ApiError(400, "invalid_request", "Username is required");
        if (users.isEmpty()) throw new ApiError(409, "bootstrap_required", "No account exists yet");
        String ipKey = "ip:" + remoteAddress;
        String userKey = "user:" + ipKey + "|" + name.toLowerCase(Locale.ROOT);
        requireNotLimited(ipKey);
        requireNotLimited(userKey);

        Optional<UserStore.User> found = users.find(name);
        boolean valid;
        if (found.isEmpty()) {
            hasher.dummyVerify(password, config.authentication().password());
            valid = false;
        } else {
            valid = hasher.verify(password, found.orElseThrow().password());
        }
        if (!valid) {
            limiter.recordFailure(ipKey);
            limiter.recordFailure(userKey);
            Log.warn("Failed sign-in for ''{0}'' from {1}", name, remoteAddress);
            throw new ApiError(401, "invalid_credentials", "Username or password is incorrect");
        }
        limiter.reset(userKey);
        UserStore.User user = found.orElseThrow();
        SessionStore.Created created = sessions.create(user.username(), user.role());
        return new Login(created.token(), created.session());
    }

    public Login bootstrap(String token, String username, char[] password) throws ApiError {
        if (!users.isEmpty()) throw new ApiError(409, "bootstrap_not_required", "An account already exists");
        BootstrapEnrollment current = enrollment.get();
        if (current == null || !current.active()) {
            throw new ApiError(410, "enrollment_expired", "Enrollment window is closed; restart the server");
        }
        String name = normalise(username);
        if (name == null || name.length() < 3) {
            throw new ApiError(400, "invalid_username", "Use 3-32 characters: letters, digits, dot, dash, underscore");
        }
        PasswordPolicy.Violation violation = PasswordPolicy.check(name, password);
        if (violation != null) throw new ApiError(400, violation.code(), "Password does not meet the policy");
        if (tokenRequired && !current.verify(token)) {
            throw new ApiError(401, "invalid_enrollment_token", "Enrollment token is incorrect");
        }
        PasswordRecord record = hasher.hash(password, config.authentication().password());
        try {
            users.createFirstAdmin(name, record);
        } catch (UserStore.UserStoreException e) {
            throw new ApiError(500, "storage_unavailable", "Cannot persist the account", e);
        }
        current.revoke();
        Log.info(tokenRequired
            ? "Administrator account ''{0}'' created; enrollment token is now invalid"
            : "Administrator account ''{0}'' created", name);
        SessionStore.Created created = sessions.create(name, Role.ADMIN);
        return new Login(created.token(), created.session());
    }

    public void changePassword(SessionStore.Session session, char[] current, char[] next) throws ApiError {
        UserStore.User user = users.find(session.username())
            .orElseThrow(() -> new ApiError(401, "unauthenticated", "Session is no longer valid"));
        if (!hasher.verify(current, user.password())) {
            throw new ApiError(403, "invalid_credentials", "Current password is incorrect");
        }
        PasswordPolicy.Violation violation = PasswordPolicy.check(user.username(), next);
        if (violation != null) throw new ApiError(400, violation.code(), "Password does not meet the policy");
        PasswordRecord record = hasher.hash(next, config.authentication().password());
        try {
            users.replacePassword(user.username(), record);
        } catch (UserStore.UserStoreException e) {
            throw new ApiError(500, "storage_unavailable", "Cannot persist the new password", e);
        }
        sessions.invalidateUser(user.username());
    }

    public Optional<SessionStore.Session> authenticate(String cookieValue) {
        return sessions.lookup(cookieValue);
    }

    public void logout(String cookieValue) {
        sessions.invalidate(cookieValue);
    }

    private void requireNotLimited(String key) throws ApiError {
        RateLimiter.Decision decision = limiter.check(key);
        if (!decision.allowed()) throw ApiError.tooManyRequests(decision.retryAfterSeconds());
    }

    private static String normalise(String username) {
        if (username == null) return null;
        String value = username.strip();
        if (value.isEmpty() || value.length() > 64) return null;
        return value;
    }
}
