package dev.nettest.core.log;

/** Destination for log records, provided by the platform layer (SLF4J, Log4j, ...). */
@FunctionalInterface
public interface LogSink {
    /**
     * Emits a record.
     *
     * @param level   severity
     * @param logger  originating logger name, e.g. a Rust module path
     * @param message formatted message
     * @param error   optional cause, may be {@code null}
     */
    void log(LogLevel level, String logger, String message, Throwable error);
}
