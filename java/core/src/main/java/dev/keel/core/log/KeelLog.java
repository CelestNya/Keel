package dev.keel.core.log;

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
public final class KeelLog {
    private static volatile LogSink sink = KeelLog::julSink;
    private static volatile LogLevel threshold = LogLevel.INFO;

    private KeelLog() {
    }

    /** Routes all records to {@code sink}. */
    public static void install(LogSink sink, LogLevel threshold) {
        KeelLog.sink = Objects.requireNonNull(sink, "sink");
        KeelLog.threshold = Objects.requireNonNull(threshold, "threshold");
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
        log(LogLevel.ERROR, "keel", message, error);
    }

    public static void warn(String message) {
        log(LogLevel.WARN, "keel", message, null);
    }

    public static void info(String message) {
        log(LogLevel.INFO, "keel", message, null);
    }

    public static void debug(String message) {
        log(LogLevel.DEBUG, "keel", message, null);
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
