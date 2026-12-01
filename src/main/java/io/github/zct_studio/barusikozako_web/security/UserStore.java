// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.security;

import io.github.zct_studio.barusikozako_web.util.Json;
import io.github.zct_studio.barusikozako_web.util.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class UserStore {
    private static final int MAX_USERS = 32;
    private static final int MAX_FILE_BYTES = 256 * 1024;

    public static final class UserStoreException extends Exception {
        public UserStoreException(String message) { super(message); }
        public UserStoreException(String message, Throwable cause) { super(message, cause); }
    }

    public record User(String username, Role role, PasswordRecord password, Instant createdAt) {}

    private final Path file;
    private final Map<String, User> users = new LinkedHashMap<>();

    private UserStore(Path file) { this.file = file; }

    public static UserStore open(Path file) throws UserStoreException {
        UserStore store = new UserStore(file.toAbsolutePath().normalize());
        store.load();
        return store;
    }

    public Path file() { return file; }

    private void load() throws UserStoreException {
        if (!Files.exists(file)) return;
        try {
            if (Files.size(file) > MAX_FILE_BYTES) throw new UserStoreException("user store is too large / 用户库过大");
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (text.isBlank()) return;
            Object parsed = Json.parse(text, MAX_FILE_BYTES);
            if (!(parsed instanceof Map<?, ?> root)) throw new UserStoreException("user store root must be an object");
            Object schema = root.get("schema");
            if (!(schema instanceof Number number) || number.intValue() != 1) {
                throw new UserStoreException("user store schema must be 1 / 用户库版本必须为 1");
            }
            Object list = root.get("users");
            if (list == null) return;
            if (!(list instanceof List<?> entries)) throw new UserStoreException("users must be an array");
            if (entries.size() > MAX_USERS) throw new UserStoreException("too many users / 用户过多");
            for (Object entry : entries) {
                User user = readUser(entry);
                if (users.putIfAbsent(user.username().toLowerCase(Locale.ROOT), user) != null) {
                    throw new UserStoreException("duplicate user: " + user.username());
                }
            }
        } catch (Json.ParseException | IOException e) {
            throw new UserStoreException("cannot read user store " + file + ": " + e.getMessage(), e);
        }
    }

    private static User readUser(Object entry) throws UserStoreException {
        if (!(entry instanceof Map<?, ?> map)) throw new UserStoreException("user entry must be an object");
        Object name = map.get("username");
        if (!(name instanceof String username) || username.isBlank() || username.length() > 64) {
            throw new UserStoreException("invalid user name / 用户名无效");
        }
        Role role = Role.parse(map.get("role") instanceof String r ? r : null);
        if (role == null) throw new UserStoreException("invalid role for " + username);
        if (!(map.get("password") instanceof Map<?, ?> password)) {
            throw new UserStoreException("missing password record for " + username);
        }
        try {
            PasswordRecord record = new PasswordRecord(
                string(password, "algorithm"),
                string(password, "salt"),
                string(password, "hash"),
                integer(password, "saltBytes"),
                integer(password, "hashBytes"),
                integer(password, "iterations"),
                Instant.parse(string(password, "createdAt")));
            return new User(username, role, record, record.createdAt());
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException e) {
            throw new UserStoreException("invalid password record for " + username + ": " + e.getMessage(), e);
        }
    }

    private static String string(Map<?, ?> map, String key) throws UserStoreException {
        Object value = map.get(key);
        if (value instanceof String s && !s.isBlank()) return s;
        throw new UserStoreException("missing field " + key);
    }

    private static int integer(Map<?, ?> map, String key) throws UserStoreException {
        Object value = map.get(key);
        if (value instanceof Number n) return n.intValue();
        throw new UserStoreException("missing field " + key);
    }

    public synchronized boolean isEmpty() { return users.isEmpty(); }

    public synchronized int size() { return users.size(); }

    public synchronized Optional<User> find(String username) {
        if (username == null) return Optional.empty();
        return Optional.ofNullable(users.get(username.toLowerCase(Locale.ROOT)));
    }

    public synchronized List<User> users() { return List.copyOf(users.values()); }
    
    public synchronized User createFirstAdmin(String username, PasswordRecord password) throws UserStoreException {
        if (!users.isEmpty()) throw new UserStoreException("user store is not empty");
        return addUser(username, Role.ADMIN, password);
    }
    
    public synchronized User addUser(String username, Role role, PasswordRecord password) throws UserStoreException {
        if (!validName(username)) throw new UserStoreException("invalid user name / 用户名无效");
        if (users.size() >= MAX_USERS) throw new UserStoreException("too many users / 用户过多");
        String key = username.toLowerCase(Locale.ROOT);
        if (users.containsKey(key)) throw new UserStoreException("user already exists / 用户已存在");
        User user = new User(username, role, password, Instant.now());
        users.put(key, user);
        try {
            persist();
        } catch (UserStoreException failure) {
            users.remove(key);
            throw failure;
        }
        return user;
    }

    public synchronized void replacePassword(String username, PasswordRecord password) throws UserStoreException {
        String key = username.toLowerCase(Locale.ROOT);
        User existing = users.get(key);
        if (existing == null) throw new UserStoreException("unknown user");
        users.put(key, new User(existing.username(), existing.role(), password, existing.createdAt()));
        try {
            persist();
        } catch (UserStoreException failure) {
            users.put(key, existing);
            throw failure;
        }
    }

    private static boolean validName(String username) {
        if (username == null) return false;
        if (username.length() < 3 || username.length() > 32) return false;
        for (int i = 0; i < username.length(); i++) {
            char c = username.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || c == '_' || c == '-' || c == '.';
            if (!ok) return false;
        }
        return true;
    }

    private void persist() throws UserStoreException {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", 1);
        List<Object> list = new ArrayList<>();
        for (User user : users.values()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("username", user.username());
            entry.put("role", user.role().id());
            Map<String, Object> password = new LinkedHashMap<>();
            password.put("algorithm", user.password().algorithm());
            password.put("salt", user.password().salt());
            password.put("hash", user.password().hash());
            password.put("saltBytes", user.password().saltBytes());
            password.put("hashBytes", user.password().hashBytes());
            password.put("iterations", user.password().iterations());
            password.put("createdAt", user.password().createdAt().toString());
            entry.put("password", password);
            entry.put("createdAt", user.createdAt().toString());
            list.add(entry);
        }
        root.put("users", list);

        StringBuilder text = new StringBuilder();
        try {
            Json.write(root, text);
        } catch (IOException e) {
            throw new UserStoreException("cannot encode user store", e);
        }
        Path parent = file.getParent();
        Path temp = null;
        try {
            if (parent != null) Files.createDirectories(parent);
            temp = Files.createTempFile(parent, "users", ".tmp");
            Files.writeString(temp, text, StandardCharsets.UTF_8);
            restrictPermissions(temp);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } catch (IOException e) {
            throw new UserStoreException("cannot write user store " + file + ": " + e.getMessage(), e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException e) {
                    Log.warn("Unable to remove temporary user store {0}", temp);
                }
            }
        }
    }

    private static void restrictPermissions(Path path) {
        try {
            Files.setPosixFilePermissions(path, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException | IOException ignored) {

        }
    }
}
