package dev.keel.mc;

import dev.keel.core.Keel;
import dev.keel.core.config.ConfigStore;
import dev.keel.core.config.KeelConfig;
import dev.keel.core.log.LogLevel;
import dev.keel.core.log.KeelLog;
import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.netty.ConnectionMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Loader-independent bootstrap shared by every platform entrypoint. */
public final class KeelMod {
    private static final Logger LOGGER = LoggerFactory.getLogger(Keel.NAME);
    private static volatile ConfigStore store;
    private static volatile Path chunkDirectory;
    private static volatile Path traceDirectory = Paths.get("keel", "traces");

    private KeelMod() {
    }

    /**
     * Initialises logging, configuration and the native transport.
     *
     * @param configDir the loader's configuration directory
     * @param gameDir   the game directory, used to cache the extracted native library
     */
    public static void initialize(Path configDir, Path gameDir) {
        KeelLog.install(KeelMod::log, LOGGER.isDebugEnabled() ? LogLevel.DEBUG : LogLevel.INFO);
        try {
            store = new ConfigStore(configDir.resolve(Keel.MOD_ID + ".properties"));
        } catch (IOException | IllegalArgumentException e) {
            KeelLog.error("Could not read configuration, using defaults", e);
        }
        NativeLibrary.load(gameDir.resolve(".keel").resolve("natives"));
        chunkDirectory = gameDir.resolve(".keel").resolve("terrain");
        traceDirectory = gameDir.resolve("keel").resolve("traces");
        ConnectionMetrics.setAutoTrace(config().traceEnabled() ? traceSettings() : null);
    }

    public static Path chunkDirectory() {
        return chunkDirectory;
    }

    /** Where packet traces are written, with the configured size limit. */
    public static ConnectionMetrics.TraceSettings traceSettings() {
        return new ConnectionMetrics.TraceSettings(traceDirectory, (long) config().traceMaxMegabytes() << 20);
    }

    public static ConfigStore store() { return store; }

    public static KeelConfig clientConfig() {
        return store == null ? KeelConfig.DEFAULTS : store.saved();
    }

    /** Server-side settings, excluding pending listener changes. */
    public static KeelConfig config() {
        return store == null ? KeelConfig.DEFAULTS : store.server();
    }

    private static void log(LogLevel level, String logger, String message, Throwable error) {
        String line = logger.equals("keel") ? message : "[" + logger + "] " + message;
        switch (level) {
            case ERROR: LOGGER.error(line, error); break;
            case WARN: LOGGER.warn(line, error); break;
            case INFO: LOGGER.info(line, error); break;
            case DEBUG: LOGGER.debug(line, error); break;
            default: LOGGER.trace(line, error); break;
        }
    }
}
