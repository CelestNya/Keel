package dev.nettest.core.log;

import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Minimal logging facade.
 *
 * <p>The loader-independent modules cannot depend on a specific logging library because
 * the supported Minecraft versions ship different ones. The platform layer installs a
 * {@link LogSink} at start-up; until then records go to {@code java.util.logging}.
 */
public final class NetTestLog {
    private static volatile LogSink sink = NetTestLog::julSink;
    private static volatile LogLevel threshold = LogLevel.INFO;

    private NetTestLog() {
    }

    /** Routes all records to {@code sink}. */
    public static void install(LogSink sink, LogLevel threshold) {
        NetTestLog.sink = Objects.requireNonNull(sink, "sink");
        NetTestLog.threshold = Objects.requireNonNull(threshold, "threshold");
    }

    /** The most verbose level currently emitted. */
    public static LogLevel threshold() {
        return threshold;
    }

    public static boolean isEnabled(LogLevel level) {
        return level.code() <= threshold.code();
    }

    public static void log(LogLevel level, String logger, String message, Throwable error) {
        if (isEnabled(level)) {
            sink.log(level, logger, message, error);
        }
    }

    public static void error(String message, Throwable error) {
        log(LogLevel.ERROR, "nettest", message, error);
    }

    public static void warn(String message) {
        log(LogLevel.WARN, "nettest", message, null);
    }

    public static void info(String message) {
        log(LogLevel.INFO, "nettest", message, null);
    }

    public static void debug(String message) {
        log(LogLevel.DEBUG, "nettest", message, null);
    }

    private static void julSink(LogLevel level, String logger, String message, Throwable error) {
        Level julLevel;
        switch (level) {
            case ERROR: julLevel = Level.SEVERE; break;
            case WARN: julLevel = Level.WARNING; break;
            case INFO: julLevel = Level.INFO; break;
            case DEBUG: julLevel = Level.FINE; break;
            default: julLevel = Level.FINEST; break;
        }
        Logger.getLogger(logger).log(julLevel, message, error);
    }
}
