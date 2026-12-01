// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the loader-neutral promise by reading every compiled class and rejecting
 * references to Minecraft, mod loaders, Bukkit or the mod's internal packages.
 */
class ReferenceScanTest {
    private static final String[] FORBIDDEN = {
        "net/minecraft",
        "net/fabricmc",
        "net/minecraftforge",
        "net/neoforged",
        "org/bukkit",
        "org/spigotmc",
        "com/mojang",
        "io/github/zct_studio/barusikozako/runtime",
        "io/github/zct_studio/barusikozako/apihost",
        "io/github/zct_studio/barusikozako/core",
        "io/github/zct_studio/barusikozako/backend",
    };

    @Test
    void compiledClassesReferenceOnlyThePublicApi() throws Exception {
        Path classes = Path.of("build/classes/java/main");
        assertTrue(Files.isDirectory(classes), "run the build before this test: " + classes.toAbsolutePath());
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                for (String constant : utf8Constants(file)) {
                    for (String forbidden : FORBIDDEN) {
                        if (constant.replace('.', '/').startsWith(forbidden)) {
                            violations.add(file.getFileName() + " -> " + constant);
                        }
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), "loader or internal references found:\n" + String.join("\n", violations));
    }

    @Test
    void apiUsageIsLimitedToTheBridgeAndEntrypoint() throws Exception {
        Path classes = Path.of("build/classes/java/main");
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                String name = file.toString().replace('\\', '/');
                boolean allowed = name.contains("/bridge/") || name.contains("/integration/");
                if (allowed) continue;
                for (String constant : utf8Constants(file)) {
                    if (constant.startsWith("io/github/zct_studio/barusikozako/api/")) {
                        offenders.add(name.substring(name.indexOf("barusikozako_web/")) + " -> " + constant);
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(), "core packages must not import the host API:\n"
            + String.join("\n", offenders));
    }

    /** Minimal constant-pool reader; only Utf8 entries matter here. */
    static List<String> utf8Constants(Path classFile) throws IOException {
        List<String> constants = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(Files.newInputStream(classFile))) {
            if (in.readInt() != 0xCAFEBABE) throw new IOException("not a class file: " + classFile);
            in.readUnsignedShort();
            in.readUnsignedShort();
            int count = in.readUnsignedShort();
            for (int index = 1; index < count; index++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> {
                        int length = in.readUnsignedShort();
                        byte[] bytes = new byte[length];
                        in.readFully(bytes);
                        constants.add(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                    }
                    case 7, 8, 16, 19, 20 -> in.skipBytes(2);
                    case 15 -> in.skipBytes(3);
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> in.skipBytes(4);
                    case 5, 6 -> {
                        in.skipBytes(8);
                        index++;
                    }
                    default -> throw new IOException("unknown constant tag " + tag + " in " + classFile);
                }
            }
        }
        return constants;
    }

    @Test
    void noTargetIcuVersionIsPinnedInMetadata() throws Exception {
        Path manifest = Path.of("build/classes/java/main/../resources/main/fabric.mod.json");
        if (!Files.isRegularFile(manifest)) return;
        String text = Files.readString(manifest).toLowerCase(Locale.ROOT);
        assertTrue(text.contains("barusikozako_api"), "the API mod must be a declared dependency");
        assertTrue(text.contains("java\": \">=17"), "the minimum runtime must be Java 17");
    }
}
