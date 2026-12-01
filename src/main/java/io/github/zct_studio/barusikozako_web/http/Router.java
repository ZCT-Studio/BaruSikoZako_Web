// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.http;

import io.github.zct_studio.barusikozako_web.security.Role;
import io.github.zct_studio.barusikozako_web.security.SessionStore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

public final class Router {

    public enum Access { PUBLIC, USER, ADMIN }

    @FunctionalInterface
    public interface Handler {
        void handle(Request request, SessionStore.Session session) throws Exception;
    }

    public record Match(Handler handler, Map<String, String> parameters, Access access) {}

    private record Route(String method, List<String> pattern, Handler handler, Access access) {}

    private final List<Route> routes = new ArrayList<>();

    public Router add(String method, String pattern, Access access, Handler handler) {
        List<String> segments = Stream.of(pattern.split("/")).filter(s -> !s.isEmpty()).toList();
        routes.add(new Route(method.toUpperCase(Locale.ROOT), segments, handler, access));
        return this;
    }

    public Match match(String method, List<String> segments) {
        String normalised = method.toUpperCase(Locale.ROOT);
        String effective = normalised.equals("HEAD") ? "GET" : normalised;
        for (Route route : routes) {
            if (!route.method.equals(effective)) continue;
            if (route.pattern.size() != segments.size()) continue;
            Map<String, String> parameters = new HashMap<>();
            boolean matched = true;
            for (int i = 0; i < segments.size(); i++) {
                String expected = route.pattern.get(i);
                String actual = segments.get(i);
                if (expected.startsWith("{") && expected.endsWith("}")) {
                    String name = expected.substring(1, expected.length() - 1);
                    if (actual.isEmpty() || actual.length() > 256) { matched = false; break; }
                    parameters.put(name, actual);
                } else if (!expected.equals(actual)) {
                    matched = false;
                    break;
                }
            }
            if (matched) return new Match(route.handler, Map.copyOf(parameters), route.access);
        }
        return null;
    }

    public Optional<String> allowedMethods(List<String> segments) {
        List<String> methods = routes.stream()
            .filter(route -> route.pattern.size() == segments.size())
            .filter(route -> {
                for (int i = 0; i < segments.size(); i++) {
                    String expected = route.pattern.get(i);
                    if (!expected.startsWith("{") && !expected.equals(segments.get(i))) return false;
                }
                return true;
            })
            .map(Route::method)
            .distinct()
            .sorted()
            .toList();
        return methods.isEmpty() ? Optional.empty() : Optional.of(String.join(", ", methods));
    }

    public static boolean allows(Role role, Access access) {
        return switch (access) {
            case PUBLIC -> true;
            case USER -> role != null;
            case ADMIN -> role == Role.ADMIN;
        };
    }
}
