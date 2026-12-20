package dev.nettest.mc;

import dev.nettest.core.NetTest;
import dev.nettest.core.config.NetTestConfig;
import dev.nettest.core.log.LogLevel;
import dev.nettest.core.log.NetTestLog;
import dev.nettest.core.nativeio.NativeLibrary;
import dev.nettest.netty.ConnectionMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Loader-independent bootstrap shared by every platform entrypoint. */
public final class NetTestMod {
    private static final Logger LOGGER = LoggerFactory.getLogger(NetTest.NAME);
    private static volatile NetTestConfig config = NetTestConfig.DEFAULTS;
    private static volatile Path traceDirectory = Paths.get("nettest", "traces");

    private NetTestMod() {
    }

    /**
     * Initialises logging, configuration and the native transport.
     *
     * @param configDir the loader's configuration directory
     * @param gameDir   the game directory, used to cache the extracted native library
     */
    public static void initialize(Path configDir, Path gameDir) {
        NetTestLog.install(NetTestMod::log, LOGGER.isDebugEnabled() ? LogLevel.DEBUG : LogLevel.INFO);
        try {
            config = NetTestConfig.load(configDir.resolve(NetTest.MOD_ID + ".properties"));
        } catch (IOException e) {
            NetTestLog.error("Could not read configuration, using defaults", e);
        }
        NativeLibrary.load(gameDir.resolve(".nettest").resolve("natives"));
        traceDirectory = gameDir.resolve("nettest").resolve("traces");
        if (config.traceEnabled()) {
            ConnectionMetrics.setAutoTrace(traceSettings());
        }
    }

    /** Where packet traces are written, with the configured size limit. */
    public static ConnectionMetrics.TraceSettings traceSettings() {
        return new ConnectionMetrics.TraceSettings(traceDirectory, (long) config.traceMaxMegabytes() << 20);
    }

    /** The active configuration. */
    public static NetTestConfig config() {
        return config;
    }

    private static void log(LogLevel level, String logger, String message, Throwable error) {
        String line = logger.equals("nettest") ? message : "[" + logger + "] " + message;
        switch (level) {
            case ERROR: LOGGER.error(line, error); break;
            case WARN: LOGGER.warn(line, error); break;
            case INFO: LOGGER.info(line, error); break;
            case DEBUG: LOGGER.debug(line, error); break;
            default: LOGGER.trace(line, error); break;
        }
    }
}
