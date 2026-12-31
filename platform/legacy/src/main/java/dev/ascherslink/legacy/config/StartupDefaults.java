package dev.ascherslink.legacy.config;

/**
 * Process-start defaults that must be in place before FML's network classes initialize.
 *
 * FMLNetworkHandler reads fml.readTimeout once in its static initializer (default 30s). AschersLink
 * keeps its own Netty read timeouts at 120s and mirrors the old NetFix fallback so other components
 * that consult the property see the same value. An explicit user value always wins.
 */
public final class StartupDefaults {
    public static final String READ_TIMEOUT_PROPERTY = "fml.readTimeout";
    public static final String READ_TIMEOUT_SECONDS = "120";

    private StartupDefaults() {}

    /** Sets the FORGE read timeout to 120 seconds unless the user already provided a value. */
    public static void applyReadTimeoutFallback() {
        try {
            if (System.getProperty(READ_TIMEOUT_PROPERTY) == null) {
                System.setProperty(READ_TIMEOUT_PROPERTY, READ_TIMEOUT_SECONDS);
            }
        } catch (SecurityException failure) {
            System.err.println("[AschersLink] Could not set " + READ_TIMEOUT_PROPERTY + " default: " + failure);
        }
    }
}
