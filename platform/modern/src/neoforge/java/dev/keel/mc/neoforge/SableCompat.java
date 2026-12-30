package dev.keel.mc.neoforge;

import dev.keel.core.log.KeelLog;

import java.util.function.BooleanSupplier;

/** Sable binds UDP on the game port and tries to decode even QUIC probes as game packets. */
public final class SableCompat {
    private static final BooleanSupplier DISABLED = findSetting();

    private SableCompat() {}

    private static BooleanSupplier findSetting() {
        try {
            var config = Class.forName("dev.ryanhcode.sable.SableConfig", false, SableCompat.class.getClassLoader());
            return (BooleanSupplier) config.getField("DISABLE_UDP_PIPELINE").get(null);
        } catch (ClassNotFoundException absent) {
            return null;
        } catch (ReflectiveOperationException | ClassCastException | LinkageError error) {
            KeelLog.debug("Could not check Sable UDP configuration: " + error);
            return null;
        }
    }

    public static boolean reservesPort(int quicPort, int gamePort) {
        return reservesPort(quicPort, gamePort, DISABLED);
    }

    static boolean reservesPort(int quicPort, int gamePort, BooleanSupplier disabled) {
        if (disabled == null || (quicPort != 0 && quicPort != gamePort)) return false;
        try {
            return !disabled.getAsBoolean();
        } catch (IllegalStateException unloaded) {
            return false;
        }
    }
}
