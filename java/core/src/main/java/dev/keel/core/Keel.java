package dev.keel.core;

/** Project-wide constants. */
public final class Keel {
    /** Mod identifier used for configuration files and logging. */
    public static final String MOD_ID = "keel";

    /** Human-readable project name. */
    public static final String NAME = "Keel";

    /** Keel wire protocol revision; must match {@code PROTOCOL_VERSION} in keel-core. */
    public static final int PROTOCOL_VERSION = 1;

    private Keel() {
    }
}
