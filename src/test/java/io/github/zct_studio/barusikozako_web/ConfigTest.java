// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.config.ConfigLoader;
import io.github.zct_studio.barusikozako_web.config.ConfigTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigTest {
    @TempDir
    Path directory;

    private Config load(String text) throws Exception {
        Path file = directory.resolve("barusikozako_web.yml");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return ConfigLoader.load(file);
    }

    private String minimal(String extra) {
        return """
            schema: 1
            server:
              enabled: true
              bind: "127.0.0.1"
              port: 8443
              protocol: https
            tls:
              keyStore: "server.p12"
            authentication:
              password:
                algorithm: PBKDF2WithHmacSHA256
                saltBytes: 16
                hashBytes: 32
                iterations: 600000
              session:
                tokenBytes: 32
                idleTimeoutSeconds: 1800
                maxLifetimeSeconds: 86400
                maxSessions: 8
              rateLimit:
                maxAttempts: 5
                windowSeconds: 60
            """.replace("            ", "") + extra;
    }

    @Test
    void templateIsValidAndBilingual() throws Exception {
        Path file = directory.resolve("config/barusikozako_web/barusikozako_web.yml");
        ConfigTemplate.createIfMissing(file);
        String text = Files.readString(file, StandardCharsets.UTF_8);
        // Every option is preceded by an English line and a Chinese line.
        assertTrue(text.contains("# Enable the web interface."));
        assertTrue(text.contains("# 是否启用 Web 界面。"));
        Config config = ConfigLoader.load(file);
        assertEquals(8443, config.server().port());
        assertEquals(600_000, config.authentication().password().iterations());
        assertFalse(config.server().secure());
        assertFalse(config.server().allowRemoteHttp(), "the default template must not expose plaintext http");
        assertTrue(text.contains("allowRemoteHttp: false"));
        assertTrue(text.contains("# 允许在非回环地址上使用明文 http"));
        assertEquals("http://127.0.0.1:8443", config.server().origin());
        assertEquals("world", config.integration().sourceId());
    }

    @Test
    void missingFileIsFatal() {
        assertThrows(ConfigLoader.ConfigException.class,
            () -> ConfigLoader.load(directory.resolve("absent.yml")));
    }

    @Test
    void unknownKeyIsRejected() {
        ConfigLoader.ConfigException failure = assertThrows(ConfigLoader.ConfigException.class,
            () -> load(minimal("").replace("protocol: https", "protocol: https\n  mystery: 1")));
        assertTrue(failure.getMessage().contains("unknown setting"), failure.getMessage());
    }

    @Test
    void duplicateKeyIsRejected() {
        assertThrows(ConfigLoader.ConfigException.class, () -> load("""
            schema: 1
            schema: 1
            """));
    }

    @Test
    void tabIndentationIsRejected() {
        assertThrows(ConfigLoader.ConfigException.class, () -> load("schema: 1\nserver:\n\tenabled: true\n"));
    }

    @Test
    void weakIterationCountIsRejected() {
        ConfigLoader.ConfigException failure = assertThrows(ConfigLoader.ConfigException.class,
            () -> load(minimal("").replace("iterations: 600000", "iterations: 100000")));
        assertTrue(failure.getMessage().contains("600000"));
    }

    @Test
    void shortSaltIsRejected() {
        assertThrows(ConfigLoader.ConfigException.class,
            () -> load(minimal("").replace("saltBytes: 16", "saltBytes: 8")));
    }

    @Test
    void shortHashIsRejected() {
        assertThrows(ConfigLoader.ConfigException.class,
            () -> load(minimal("").replace("hashBytes: 32", "hashBytes: 16")));
    }

    @Test
    void plaintextOnPublicInterfaceIsRejected() throws Exception {
        String text = minimal("")
            .replace("protocol: https", "protocol: http\n  plaintextRiskAcknowledged: true")
            .replace("bind: \"127.0.0.1\"", "bind: \"0.0.0.0\"");
        ConfigLoader.ConfigException failure = assertThrows(ConfigLoader.ConfigException.class, () -> load(text));
        assertTrue(failure.getMessage().contains("loopback"), failure.getMessage());
        assertTrue(failure.getMessage().contains("allowRemoteHttp"), failure.getMessage());
    }

    @Test
    void remoteHttpIsAcceptedWithExplicitOptIn() throws Exception {
        String text = minimal("")
            .replace("protocol: https",
                "protocol: http\n  plaintextRiskAcknowledged: true\n  allowRemoteHttp: true")
            .replace("bind: \"127.0.0.1\"", "bind: \"0.0.0.0\"");
        Config config = load(text);
        assertTrue(config.server().allowRemoteHttp());
        assertEquals(Config.Protocol.HTTP, config.server().protocol());
        assertEquals("http://0.0.0.0:8443", config.server().origin());
    }

    @Test
    void remoteHttpStillRequiresRiskAcknowledgement() throws Exception {
        String text = minimal("")
            .replace("protocol: https", "protocol: http\n  allowRemoteHttp: true")
            .replace("bind: \"127.0.0.1\"", "bind: \"0.0.0.0\"");
        ConfigLoader.ConfigException failure = assertThrows(ConfigLoader.ConfigException.class, () -> load(text));
        assertTrue(failure.getMessage().contains("plaintextRiskAcknowledged"), failure.getMessage());
    }

    @Test
    void httpsOnPublicInterfaceNeedsNoOptIn() throws Exception {
        String text = minimal("").replace("bind: \"127.0.0.1\"", "bind: \"0.0.0.0\"");
        Config config = load(text);
        assertFalse(config.server().allowRemoteHttp());
        assertEquals("https://0.0.0.0:8443", config.server().origin());
    }

    @Test
    void plaintextWithoutAcknowledgementIsRejected() throws Exception {
        String text = minimal("").replace("protocol: https", "protocol: http");
        ConfigLoader.ConfigException failure = assertThrows(ConfigLoader.ConfigException.class, () -> load(text));
        assertTrue(failure.getMessage().contains("plaintextRiskAcknowledged"));
    }

    @Test
    void plaintextLoopbackWithAcknowledgementIsAccepted() throws Exception {
        String text = minimal("").replace("protocol: https",
            "protocol: http\n  plaintextRiskAcknowledged: true");
        Config config = load(text);
        assertEquals(Config.Protocol.HTTP, config.server().protocol());
        assertEquals("http://127.0.0.1:8443", config.server().origin());
    }

    @Test
    void ipv6BindIsBracketedInOrigin() throws Exception {
        String text = minimal("").replace("bind: \"127.0.0.1\"", "bind: \"[::1]\"");
        Config config = load(text);
        assertEquals("::1", config.server().hostLiteral());
        assertEquals("https://[::1]:8443", config.server().origin());
    }

    @Test
    void schemaMismatchIsRejected() {
        assertThrows(ConfigLoader.ConfigException.class,
            () -> load(minimal("").replace("schema: 1", "schema: 2")));
    }

    @Test
    void sessionLifetimeBelowIdleTimeoutIsRejected() {
        assertThrows(ConfigLoader.ConfigException.class,
            () -> load(minimal("").replace("maxLifetimeSeconds: 86400", "maxLifetimeSeconds: 900")));
    }

    @Test
    void oversizedFileIsRejected() throws Exception {
        String filler = "# " + "x".repeat(70_000) + "\n";
        assertThrows(ConfigLoader.ConfigException.class, () -> load(minimal(filler)));
    }

    @Test
    void unsupportedAlgorithmIsRejected() {
        assertThrows(ConfigLoader.ConfigException.class,
            () -> load(minimal("").replace("PBKDF2WithHmacSHA256", "MD5")));
    }

    @Test
    void unsupportedKeystoreTypeIsRejected() {
        assertThrows(ConfigLoader.ConfigException.class,
            () -> load(minimal("").replace("keyStore: \"server.p12\"",
                "keyStore: \"server.p12\"\n  keyStoreType: PEM")));
    }

    @Test
    void loopbackEnrollmentSkipsTheTokenOnALoopbackBind() throws Exception {
        Config config = load(minimal(""));
        assertEquals(Config.Enrollment.LOOPBACK, config.authentication().enrollment());
        assertFalse(config.authentication().enrollmentTokenRequired());
    }

    @Test
    void loopbackEnrollmentKeepsTheTokenForAReachableBind() throws Exception {
        Config config = load(minimal("").replace("bind: \"127.0.0.1\"", "bind: \"0.0.0.0\""));
        assertTrue(config.authentication().enrollmentTokenRequired());
    }

    @Test
    void alwaysEnrollmentRequiresTheTokenOnLoopback() throws Exception {
        Config config = load(withEnrollment("always"));
        assertEquals(Config.Enrollment.ALWAYS, config.authentication().enrollment());
        assertTrue(config.authentication().enrollmentTokenRequired());
    }

    @Test
    void neverEnrollmentIsRefusedOnAReachableBind() {
        String text = withEnrollment("never").replace("bind: \"127.0.0.1\"", "bind: \"0.0.0.0\"");
        ConfigLoader.ConfigException failure = assertThrows(ConfigLoader.ConfigException.class, () -> load(text));
        assertTrue(failure.getMessage().contains("non-loopback"));
    }

    @Test
    void neverEnrollmentIsAllowedOnLoopback() throws Exception {
        Config config = load(withEnrollment("never"));
        assertEquals(Config.Enrollment.NEVER, config.authentication().enrollment());
        assertFalse(config.authentication().enrollmentTokenRequired());
    }

    @Test
    void unknownEnrollmentValueIsRejected() {
        assertThrows(ConfigLoader.ConfigException.class, () -> load(withEnrollment("sometimes")));
    }

    private String withEnrollment(String mode) {
        return minimal("").replace("windowSeconds: 60", "windowSeconds: 60\n  enrollment: " + mode);
    }

    @Test
    void auditDefaultsEnableCommandAndOperationOnly() throws Exception {
        Config config = load(minimal(""));
        assertTrue(config.audit().command());
        assertTrue(config.audit().operation());
        assertFalse(config.audit().apiCall());
        assertTrue(config.audit().apiBlacklist().contains("zakobakadsl"));
        assertFalse(config.audit().persist());
    }

    @Test
    void auditOverridesAndUnknownKey() throws Exception {
        Config custom = load(minimal("")
            + "\naudit:\n  command: false\n  operation: true\n  apiCall: true\n"
            + "  apiBlacklist: \"zakobakadsl, other_mod\"\n  persist: true\n");
        assertFalse(custom.audit().command());
        assertTrue(custom.audit().operation());
        assertTrue(custom.audit().apiCall());
        assertEquals(java.util.Set.of("zakobakadsl", "other_mod"), custom.audit().apiBlacklist());
        assertTrue(custom.audit().persist());

        assertThrows(ConfigLoader.ConfigException.class,
            () -> load(minimal("") + "\naudit:\n  extra: true\n"));
    }
}
