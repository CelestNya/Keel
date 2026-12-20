package dev.keel.core.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KeelConfigTest {
    @Test
    void boundsRecoveryAndPreservesExistingFiles(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("keel.properties");
        assertEquals(15, KeelConfig.load(file).resumeGraceSeconds());
        for (String value : new String[]{"0", "7", "15", "16", "-1", "bad"}) {
            String line = "quic.resumeGraceSeconds=" + value;
            Files.write(file, line.getBytes(StandardCharsets.UTF_8));
            int expected = value.equals("0") ? 0 : value.equals("7") ? 7 : 15;
            assertEquals(expected, KeelConfig.load(file).resumeGraceSeconds());
            assertEquals(line, Files.readAllLines(file).get(0));
        }
    }
}
