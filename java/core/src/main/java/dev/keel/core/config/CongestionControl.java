package dev.keel.core.config;

/** Shared controller selection for QUIC, Keel TCP and the terrain scheduler. */
public enum CongestionControl {
    CUBIC(0, "cubic"),
    BBR(1, "bbr"),
    NEWRENO(2, "reno");

    public static final CongestionControl DEFAULT = BBR;

    private final int nativeCode;
    private final String tcpName;

    CongestionControl(int nativeCode, String tcpName) {
        this.tcpName = tcpName;
        this.nativeCode = nativeCode;
    }

    /** Linux registers the Reno family under the name "reno". */
    public String tcpName() {
        return tcpName;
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
