package dev.nettest.core.log;

/** Log severities, ordered from most to least severe. Codes are shared with native code. */
public enum LogLevel {
    ERROR(1),
    WARN(2),
    INFO(3),
    DEBUG(4),
    TRACE(5);

    private final int code;

    LogLevel(int code) {
        this.code = code;
    }

    /** Numeric code understood by the native logger. */
    public int code() {
        return code;
    }

    /** Resolves a native level code, clamping unknown values to {@link #TRACE}. */
    public static LogLevel fromCode(int code) {
        for (LogLevel level : values()) {
            if (level.code == code) {
                return level;
            }
        }
        return TRACE;
    }
}
