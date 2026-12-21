package dev.keel.core.config;

/** Shared controller selection for the terrain scheduler and both JNI endpoints. */
public enum CongestionControl {
    CUBIC(0),
    BBR(1),
    NEWRENO(2);

    public static final CongestionControl DEFAULT = BBR;

    private final int nativeCode;

    CongestionControl(int nativeCode) {
        this.nativeCode = nativeCode;
    }

    /** These explicit codes must match keel-jni's quic::settings. */
    public int nativeCode() {
        return nativeCode;
    }

    public static CongestionControl fromName(String name) {
        for (CongestionControl controller : values()) {
            if (controller.name().equalsIgnoreCase(name)) {
                return controller;
            }
        }
        return DEFAULT;
    }
}
