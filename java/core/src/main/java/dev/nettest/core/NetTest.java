package dev.nettest.core;

/** Project-wide constants. */
public final class NetTest {
    /** Mod identifier used for configuration files and logging. */
    public static final String MOD_ID = "nettest";

    /** Human-readable project name. */
    public static final String NAME = "NetTest";

    /** NetTest wire protocol revision; must match {@code PROTOCOL_VERSION} in nettest-core. */
    public static final int PROTOCOL_VERSION = 1;

    private NetTest() {
    }
}
