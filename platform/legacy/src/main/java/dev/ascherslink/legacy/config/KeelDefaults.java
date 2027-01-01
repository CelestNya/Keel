package dev.ascherslink.legacy.config;

import dev.keel.core.config.ConfigOption;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/**
 * First-run and migration defaults for {@code config/keel.properties}.
 *
 * <p>Upstream writes every option at its own default on first launch. AschersLink instead seeds the
 * three values tuned on weak links for 1.7.10 and keeps them visible in the shared editor:
 * {@code connect.tcpDelayMillis=1500}, {@code connect.quicTimeoutMillis=4000},
 * {@code compression.adaptive=true}. A value the user changed to something else is never touched;
 * a missing key or a value equal to the upstream fallback is replaced on startup.
 */
public final class KeelDefaults {
    /** {key, tuned value, upstream fallback} */
    private static final String[][] TUNED = {
            {"connect.tcpDelayMillis", "1500", "250"},
            {"connect.quicTimeoutMillis", "4000", "1500"},
            {"compression.adaptive", "true", "false"},
    };

    private KeelDefaults() {}

    public static boolean ensure(Path file) {
        try {
            Properties properties = new Properties();
            boolean exists = Files.exists(file);
            if (exists) {
                try (InputStream in = Files.newInputStream(file)) {
                    properties.load(in);
                }
            } else {
                for (ConfigOption option : ConfigOption.values()) {
                    properties.setProperty(option.key, option.fallback);
                }
            }
            boolean changed = !exists;
            for (String[] tuned : TUNED) {
                String current = properties.getProperty(tuned[0]);
                if (current == null || current.trim().equals(tuned[2])) {
                    properties.setProperty(tuned[0], tuned[1]);
                    changed = true;
                }
            }
            if (!changed) return false;
            write(file, properties);
            return true;
        } catch (IOException | RuntimeException failure) {
            System.err.println("[AschersLink] Could not prepare keel.properties defaults: " + failure);
            return false;
        }
    }

    private static void write(Path file, Properties properties) throws IOException {
        Files.createDirectories(file.getParent());
        java.nio.file.Path temp = Files.createTempFile(file.getParent(), "keel-", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(temp)) {
                properties.store(out, "Keel configuration");
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicFailure) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
