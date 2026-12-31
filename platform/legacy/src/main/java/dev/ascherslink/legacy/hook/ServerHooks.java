package dev.ascherslink.legacy.hook;

import dev.ascherslink.legacy.config.AsConfig;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/** Server-side hooks for LAN sharing, name whitelist and ServerData UDP field NBT persistence. */
public final class ServerHooks {
    private static volatile boolean whitelistEnabled;
    private static volatile Set<String> whitelistNames = new CopyOnWriteArraySet<>();

    private static Method setOnlineMode;
    private static Method setAllowFlight;
    private static Method getConfigManager;
    private static Method isVanillaWhitelisted;
    private static Field maxPlayersField;
    private static Field udpEndpointField;
    private static Method nbtSetString;
    private static Method nbtGetString;
    private static Method nbtHasKey;

    private ServerHooks() {}

    public static void refreshWhitelist() {
        Set<String> names = new CopyOnWriteArraySet<>();
        for (String token : AsConfig.lanWhitelistRaw().split("[,;，；\\s]+")) {
            String t = token.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) names.add(t);
        }
        whitelistNames = names;
        whitelistEnabled = AsConfig.lanWhitelistEnabled();
    }

    public static boolean whitelistActive() { return whitelistEnabled; }

    public static Set<String> whitelistSnapshot() {
        return new HashSet<>(whitelistNames);
    }

    public static boolean isWhitelistedName(String name) {
        return name != null && (whitelistNames.contains(name.toLowerCase(Locale.ROOT)) || ownerNameEquals(name));
    }

    private static boolean ownerNameEquals(String name) {
        String owner = serverOwnerName();
        return owner != null && owner.equalsIgnoreCase(name);
    }

    private static String serverOwnerName() {
        try {
            Class<?> mcServer = Class.forName("net.minecraft.server.MinecraftServer");
            Object server = mcServer.getMethod("func_71276_C").invoke(null);
            if (server == null) return null;
            Object val = mcServer.getMethod("func_71214_G").invoke(server);
            return val instanceof String && !((String) val).isEmpty() ? (String) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Replaces HttpUtil.getSuitableLanPort inside IntegratedServer.shareToLAN. */
    public static int pickLanPort(Object server) {
        int preferred = AsConfig.lanPort();
        if (preferred < 1 || preferred > 65535) preferred = 25565;
        for (int offset = 0; offset <= 40; offset++) {
            int candidate = preferred + offset;
            if (candidate > 65535) candidate = 1024 + (candidate - 65536);
            if (portFree(candidate)) return candidate;
        }
        return preferred;
    }

    private static boolean portFree(int port) {
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(port));
            return true;
        } catch (IOException failure) {
            return false;
        }
    }

    /** Called at entry of IntegratedServer.shareToLAN before bind. */
    public static void onShareToLan(Object server) {
        refreshWhitelist();
        try {
            if (setOnlineMode == null) {
                setOnlineMode = server.getClass().getMethod("func_71229_d", boolean.class);
                setAllowFlight = server.getClass().getMethod("func_71245_h", boolean.class);
                getConfigManager = server.getClass().getMethod("func_71203_ab");
            }
            setOnlineMode.invoke(server, AsConfig.lanOnlineMode());
            setAllowFlight.invoke(server, AsConfig.lanAllowFlight());
            Object cm = getConfigManager.invoke(server);
            if (maxPlayersField == null) {
                maxPlayersField = dev.ascherslink.legacy.util.Reflects.field(cm, "field_72405_c");
                maxPlayersField.setAccessible(true);
            }
            maxPlayersField.setInt(cm, AsConfig.lanMaxPlayers());
        } catch (Throwable failure) {
            System.err.println("[AschersLink] apply LAN settings failed: " + failure);
        }
    }

    public static void setViewDistance(Object serverConfigManager, int viewDistance) throws ReflectiveOperationException {
        serverConfigManager.getClass().getMethod("func_152611_a", int.class)
                .invoke(serverConfigManager, Math.max(3, Math.min(20, viewDistance)));
    }

    /** Replacement for vanilla isWhiteListed(profile) inside allowUserToConnect. */
    public static boolean checkVanillaWhitelist(Object scm, Object profile) {
        if (whitelistEnabled) return true;
        try {
            if (isVanillaWhitelisted == null) {
                isVanillaWhitelisted = scm.getClass().getMethod("func_152607_e",
                        Class.forName("com.mojang.authlib.GameProfile"));
            }
            return (Boolean) isVanillaWhitelisted.invoke(scm, profile);
        } catch (Throwable failure) {
            return true;
        }
    }

    /** Wraps every ARETURN result of SCM.allowUserToConnect. */
    public static String filterWhitelist(String originalResult, Object profile) {
        if (originalResult != null || !whitelistEnabled) return originalResult;
        try {
            if (profile == null) return "AschersLink: 无法识别玩家名";
            Method getName = profile.getClass().getMethod("getName");
            Object value = getName.invoke(profile);
            String name = value instanceof String ? (String) value : null;
            if (isWhitelistedName(name)) return null;
            return "你不在本次局域网联机的按名字白名单中";
        } catch (Throwable failure) {
            return "AschersLink: 白名单检查异常";
        }
    }

    public static void writeUdpNbt(Object tag, Object serverData) {
        try {
            Field f = udpField(serverData);
            String value = f.get(serverData) instanceof String ? (String) f.get(serverData) : "";
            if (!value.isEmpty()) {
                if (nbtSetString == null) {
                    nbtSetString = tag.getClass().getMethod("func_74778_a", String.class, String.class);
                }
                nbtSetString.invoke(tag, "aschersUdp", value);
            }
        } catch (Throwable ignored) {
            // Never break vanilla servers.dat serialization.
        }
    }

    public static void readUdpNbt(Object serverData, Object tag) {
        try {
            if (nbtHasKey == null) {
                nbtHasKey = tag.getClass().getMethod("func_74764_b", String.class);
                nbtGetString = tag.getClass().getMethod("func_74779_i", String.class);
            }
            if ((Boolean) nbtHasKey.invoke(tag, "aschersUdp")) {
                Object val = nbtGetString.invoke(tag, "aschersUdp");
                if (val instanceof String) udpField(serverData).set(serverData, val);
            }
        } catch (Throwable ignored) {
            // Optional key.
        }
    }

    public static void copyUdp(Object dst, Object src) {
        try {
            udpField(dst).set(dst, udpField(src).get(src));
        } catch (Throwable ignored) {
            // Optional field.
        }
    }

    public static String getUdpEndpoint(Object serverData) {
        try {
            Object v = udpField(serverData).get(serverData);
            return v instanceof String ? (String) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void setUdpEndpoint(Object serverData, String value) {
        try {
            udpField(serverData).set(serverData, value == null ? "" : value.trim());
        } catch (Throwable ignored) {
            // Optional field.
        }
    }

    private static Field udpField(Object serverData) throws NoSuchFieldException {
        if (udpEndpointField == null || !udpEndpointField.getDeclaringClass().isAssignableFrom(serverData.getClass())) {
            udpEndpointField = serverData.getClass().getField("aschersUdpEndpoint");
        }
        return udpEndpointField;
    }
}
