package dev.ascherslink.legacy.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * AschersLink own settings: LAN defaults, per-server UDP endpoints and the FCC / pacing / QoS switches.
 * Keel keys live in config/keel.properties and are edited by the shared /keel gui editor only.
 */
public final class AsConfig {
    /** AL-owned keys accepted by /ascherslink get|set. */
    public static final List<String> OWN_KEYS = Collections.unmodifiableList(
            Arrays.asList("fcc.level", "pacing.enabled", "qos.enabled"));

    private static Path gameDir;
    private static volatile Map<String, String> clientProps = new LinkedHashMap<>();
    private static volatile Map<String, String> serverProps = new LinkedHashMap<>();
    private static volatile Map<String, String> lanProps = new LinkedHashMap<>();

    private AsConfig() {}

    public static synchronized void initialize(Path game) {
        gameDir = game.toAbsolutePath().normalize();
        loadAll();
    }

    public static Path gameDir() {
        if (gameDir != null) return gameDir;
        return new FileFallback().dir();
    }

    private static final class FileFallback {
        Path dir() {
            try {
                Class<?> mc = Class.forName("net.minecraft.client.Minecraft");
                Object inst = mc.getMethod("func_71410_x").invoke(null);
                Object dir = mc.getField("field_71412_D").get(inst);
                if (dir instanceof java.io.File) return ((java.io.File) dir).toPath().toAbsolutePath().normalize();
            } catch (Throwable ignored) {
                // Dedicated server fallback below.
            }
            return new java.io.File(".").getAbsoluteFile().toPath().normalize();
        }
    }

    private static Path configDir() { return gameDir().resolve("config"); }
    private static Path clientFile() { return configDir().resolve("ascherslink-client.properties"); }
    private static Path serverFile() { return configDir().resolve("ascherslink-server.properties"); }
    private static Path lanFile() { return configDir().resolve("ascherslink-lan.properties"); }

    public static synchronized void loadAll() {
        clientProps = readMap(clientFile());
        serverProps = readMap(serverFile());
        lanProps = readMap(lanFile());
        if (!lanProps.containsKey("lan.port")) {
            saveLan();
        }
    }

    private static Map<String, String> readMap(Path file) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!Files.exists(file)) return out;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        } catch (IOException ignored) {
            return out;
        }
        for (Map.Entry<Object, Object> e : p.entrySet()) {
            out.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
        }
        return out;
    }

    private static void writeMap(Path file, Map<String, String> values, String comment) throws IOException {
        Files.createDirectories(file.getParent());
        Properties p = new Properties();
        TreeMap<String, String> sorted = new TreeMap<>(values);
        p.putAll(sorted);
        Path part = file.resolveSibling(file.getFileName().toString() + ".part");
        try (OutputStream out = Files.newOutputStream(part)) {
            p.store(out, comment);
        }
        try {
            Files.move(part, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception atomicFailure) {
            Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void writeQuiet(Path file, Map<String, String> values, String comment) {
        try {
            writeMap(file, values, comment);
        } catch (IOException ignored) {
            // Keep in-memory state working; next save retries disk write.
        }
    }

    public static boolean saveLan() {
        Map<String, String> current = new LinkedHashMap<>(lanProps);
        current.put("lan.port", Integer.toString(lanPort()));
        current.put("lan.maxPlayers", Integer.toString(lanMaxPlayers()));
        current.put("lan.onlineMode", Boolean.toString(lanOnlineMode()));
        current.put("lan.whitelistEnabled", Boolean.toString(lanWhitelistEnabled()));
        current.put("lan.whitelist", lanWhitelistRaw());
        current.put("lan.allowFlight", Boolean.toString(lanAllowFlight()));
        writeQuiet(lanFile(), current, "AschersLink LAN defaults");
        lanProps = current;
        return true;
    }

    public static void saveLanValues(String portRaw, String maxPlayersRaw, boolean onlineMode,
                                     boolean whitelistEnabled, String whitelistRaw) throws IOException {
        int port = parseIntStrict(portRaw, 1, 65535);
        int max = parseIntStrict(maxPlayersRaw, 1, 200);
        Map<String, String> next = new LinkedHashMap<>(lanProps);
        next.put("lan.port", Integer.toString(port));
        next.put("lan.maxPlayers", Integer.toString(max));
        next.put("lan.onlineMode", Boolean.toString(onlineMode));
        next.put("lan.whitelistEnabled", Boolean.toString(whitelistEnabled));
        next.put("lan.whitelist", whitelistRaw == null ? "" : whitelistRaw.trim());
        next.put("lan.allowFlight", Boolean.toString(lanAllowFlight()));
        writeMap(lanFile(), next, "AschersLink LAN defaults");
        lanProps = next;
    }

    public static int parseIntStrict(String raw, int min, int max) throws NumberFormatException {
        if (raw == null) throw new NumberFormatException("empty");
        int v = Integer.parseInt(raw.trim());
        if (v < min || v > max) throw new NumberFormatException("range");
        return v;
    }

    public static int lanPort() { return intVal(lanProps.get("lan.port"), 25565, 1, 65535); }
    public static int lanMaxPlayers() { return intVal(lanProps.get("lan.maxPlayers"), 8, 1, 200); }
    public static boolean lanOnlineMode() { return boolVal(lanProps.get("lan.onlineMode"), true); }
    public static boolean lanWhitelistEnabled() { return boolVal(lanProps.get("lan.whitelistEnabled"), false); }
    public static String lanWhitelistRaw() { return lanProps.getOrDefault("lan.whitelist", ""); }
    public static boolean lanAllowFlight() { return boolVal(lanProps.get("lan.allowFlight"), true); }

    public static String getDirectUdp(String mainKey) {
        return clientProps.get("directUdp." + mainKey);
    }

    public static void setDirectUdp(String mainKey, String udpText) {
        Map<String, String> next = new LinkedHashMap<>(clientProps);
        String key = "directUdp." + mainKey;
        if (udpText == null || udpText.trim().isEmpty()) next.remove(key);
        else next.put(key, udpText.trim());
        clientProps = next;
        writeQuiet(clientFile(), next, "AschersLink client settings");
    }

    // ---- AL-owned runtime switches (server file wins over client file) ----

    private static String lookupOwn(String key) {
        Map<String, String> s = serverProps;
        if (s.containsKey(key)) return s.get(key);
        Map<String, String> c = clientProps;
        return c.get(key);
    }

    public static boolean ownBool(String key, boolean fallback) {
        String v = lookupOwn(key);
        return v == null ? fallback : boolVal(v, fallback);
    }

    public static int ownInt(String key, int fallback, int min, int max) {
        String v = lookupOwn(key);
        return v == null ? fallback : intVal(v, fallback, min, max);
    }

    public static int fccLevel() { return ownInt("fcc.level", 6, 1, 12); }

    /** Current value of an AL-owned key for display ("" when the key is unknown). */
    public static String ownValue(String key) {
        switch (key) {
            case "fcc.level": return Integer.toString(fccLevel());
            case "pacing.enabled": return Boolean.toString(ownBool("pacing.enabled", true));
            case "qos.enabled": return Boolean.toString(ownBool("qos.enabled", true));
            default: return "";
        }
    }

    /** Validate and persist one AL-owned key; client: prefix or serverSide selects the file. */
    public static void setOwn(boolean serverSide, String key, String raw) throws IOException {
        String canonical;
        switch (key) {
            case "fcc.level":
                canonical = Integer.toString(parseIntStrict(raw, 1, 12));
                break;
            case "pacing.enabled":
            case "qos.enabled":
                String cleaned = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
                if (!"true".equals(cleaned) && !"false".equals(cleaned)) {
                    throw new IllegalArgumentException("需要 true 或 false");
                }
                canonical = cleaned;
                break;
            default:
                throw new IllegalArgumentException("未知键（仅支持 " + OWN_KEYS + "）");
        }
        Path file = serverSide ? serverFile() : clientFile();
        Map<String, String> next = new LinkedHashMap<>(serverSide ? serverProps : clientProps);
        next.put(key, canonical);
        writeMap(file, next, "AschersLink settings");
        if (serverSide) serverProps = next;
        else clientProps = next;
    }

    private static int intVal(String raw, int fallback, int min, int max) {
        if (raw == null) return fallback;
        try {
            int v = Integer.parseInt(raw.trim());
            return v < min || v > max ? fallback : v;
        } catch (NumberFormatException failure) {
            return fallback;
        }
    }

    private static boolean boolVal(String raw, boolean fallback) {
        if (raw == null) return fallback;
        String t = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(t) || "1".equals(t) || "on".equals(t)) return true;
        if ("false".equals(t) || "0".equals(t) || "off".equals(t)) return false;
        return fallback;
    }
}
