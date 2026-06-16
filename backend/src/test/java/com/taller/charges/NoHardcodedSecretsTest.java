package com.taller.charges;

import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

class NoHardcodedSecretsTest {
    @Test
    void noLiveSecretKeysInMainSources() throws Exception {
        Path root = Path.of("src/main/java");
        try (Stream<Path> paths = Files.walk(root)) {
            var offenders = paths
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> {
                        try { return Files.readString(p).contains("sk_live_"); }
                        catch (Exception e) { throw new RuntimeException(e); }
                    })
                    .map(Path::toString)
                    .toList();
            assertTrue(offenders.isEmpty(),
                    "hardcoded live secret key found in: " + offenders);
        }
    }
}
