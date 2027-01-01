package dev.ascherslink.legacy.config;

import dev.keel.core.config.ConfigOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class KeelDefaultsTest {
    @TempDir Path game;

    private static Properties load(Path file) throws Exception {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        }
        return p;
    }

    @Test void firstRunWritesEveryOptionWithTunedValuesAndDoesNotRewrite() throws Exception {
        // Guard the upstream fallbacks the migration compares against.
        assertEquals("250", ConfigOption.DELAY.fallback);
        assertEquals("1500", ConfigOption.TIMEOUT.fallback);
        assertEquals("false", ConfigOption.ADAPTIVE.fallback);

        Path file = game.resolve("config/keel.properties");
        assertTrue(KeelDefaults.ensure(file));

        Properties p = load(file);
        assertEquals(ConfigOption.values().length, p.size(), "every option is written once");
        assertEquals("1500", p.getProperty("connect.tcpDelayMillis"));
        assertEquals("4000", p.getProperty("connect.quicTimeoutMillis"));
        assertEquals("true", p.getProperty("compression.adaptive"));

        assertFalse(KeelDefaults.ensure(file), "a tuned file needs no rewrite");
    }

    @Test void migratesFallbackValuesAndKeepsExplicitChoices() throws Exception {
        Path file = game.resolve("config/keel.properties");
        Files.createDirectories(file.getParent());
        Files.write(file, String.join("\n",
                "connect.tcpDelayMillis=250",
                "connect.quicTimeoutMillis=700",
                "compression.adaptive=false",
                "quic.port=25565",
                "").getBytes(StandardCharsets.ISO_8859_1));

        assertTrue(KeelDefaults.ensure(file));
        Properties p = load(file);
        assertEquals("1500", p.getProperty("connect.tcpDelayMillis"), "upstream fallback is migrated");
        assertEquals("700", p.getProperty("connect.quicTimeoutMillis"), "explicit user value is preserved");
        assertEquals("true", p.getProperty("compression.adaptive"), "upstream fallback is migrated");
        assertEquals("25565", p.getProperty("quic.port"));
    }

    @Test void addsOnlyMissingTunedKeys() throws Exception {
        Path file = game.resolve("config/keel.properties");
        Files.createDirectories(file.getParent());
        Files.write(file, "quic.port=25566\n".getBytes(StandardCharsets.ISO_8859_1));

        assertTrue(KeelDefaults.ensure(file));
        Properties p = load(file);
        assertEquals("25566", p.getProperty("quic.port"));
        assertEquals("1500", p.getProperty("connect.tcpDelayMillis"));
        assertEquals("4000", p.getProperty("connect.quicTimeoutMillis"));
        assertEquals("true", p.getProperty("compression.adaptive"));
        assertFalse(KeelDefaults.ensure(file));
    }
}
