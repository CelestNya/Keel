package dev.ascherslink.legacy.config;

import dev.keel.core.config.KeelConfig;
import dev.keel.legacy.LegacyNetwork;
import dev.keel.netty.ConnectionMetrics;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;

/**
 * Unified AschersLink configuration store and KeelConfig snapshot publisher.
 * Priority for Keel keys: AUTO defaults -> non-default explicit keel.properties -> advanced.* overrides.
 */
public final class AsConfig {
    private static Path gameDir;
    private static volatile Map<String, String> clientProps = new LinkedHashMap<>();
    private static volatile Map<String, String> serverProps = new LinkedHashMap<>();
    private static volatile Map<String, String> lanProps = new LinkedHashMap<>();

    /** Measured M3 AUTO defaults layered on top of upstream LEGACY_DEFAULTS (kept in sync with GUI Spec fallbacks). */
    private static final Map<String, String> AUTO_OVERRIDES = new LinkedHashMap<>();
    static {
        // M3 isolated weak-network convergence winners (paired rounds on populated testbed):
        // - t1500/q4000 keeps QUIC 5/6 on 1-Initial-loss punch and 3/3 on 3%-loss mild links (vs 0/3 at 250ms),
        //   while dead-UDP TCP fallback joins in 3.78s on average (only +1.25s over t250).
        // - compression.adaptive=true (active when server level=3 -> zstd 6 high codec) cuts saturated-link
        //   RTT inflation p50/p95 by ~14-15% and relay queue delay p95 by ~15% with no material throughput loss.
        AUTO_OVERRIDES.put("connect.tcpDelayMillis", "1500");
        AUTO_OVERRIDES.put("connect.quicTimeoutMillis", "4000");
        AUTO_OVERRIDES.put("compression.adaptive", "true");
    }

    private static Constructor<?> keelCtor;
    private static Method toProperties;
    private static Field legacyConfigField;

    private AsConfig() {}

    public static synchronized void initialize(Path game) {
        gameDir = game.toAbsolutePath().normalize();
        loadAll();
        applyKeel();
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

    public static boolean persistentChunks() {
        String v = clientProps.get("chunkCache.persistent");
        if (v == null) v = clientProps.get("persistentChunks");
        return boolVal(v, true);
    }

    public static void setPersistentChunks(boolean value) {
        Map<String, String> next = new LinkedHashMap<>(clientProps);
        next.remove("persistentChunks");
        next.put("chunkCache.persistent", Boolean.toString(value));
        clientProps = next;
        writeQuiet(clientFile(), next, "AschersLink client settings");
        applyKeel();
    }

    public static boolean autoReconnect() { return boolVal(clientProps.get("autoReconnect"), true); }

    public static synchronized void saveCommonSettings(boolean persistent, boolean autoReconnect) {
        Map<String, String> next = new LinkedHashMap<>(clientProps);
        next.remove("persistentChunks");
        next.put("chunkCache.persistent", Boolean.toString(persistent));
        next.put("autoReconnect", Boolean.toString(autoReconnect));
        clientProps = next;
        writeQuiet(clientFile(), next, "AschersLink client settings");
        applyKeel();
    }

    public static void setAutoReconnect(boolean value) {
        Map<String, String> next = new LinkedHashMap<>(clientProps);
        next.put("autoReconnect", Boolean.toString(value));
        clientProps = next;
        writeQuiet(clientFile(), next, "AschersLink client settings");
    }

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

    public static boolean advancedBool(String name, boolean fallback) {
        String v = lookupAdvanced("advanced." + name);
        return v == null ? fallback : boolVal(v, fallback);
    }

    public static int advancedInt(String name, int fallback, int min, int max) {
        String v = lookupAdvanced("advanced." + name);
        return v == null ? fallback : intVal(v, fallback, min, max);
    }

    public static String lookupAdvanced(String key) {
        Map<String, String> s = serverProps;
        if (s.containsKey(key)) return s.get(key);
        Map<String, String> c = clientProps;
        return c.get(key);
    }

    public static Map<String, String> overrides(boolean serverSide) {
        Map<String, String> base = serverSide ? serverProps : clientProps;
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, String> e : base.entrySet()) {
            if (e.getKey().startsWith("advanced.")) out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    public static Set<String> kebabOrKeelAdvancedKeys(boolean serverSide) {
        Set<String> keys = new LinkedHashSet<>();
        for (String k : overrides(serverSide).keySet()) keys.add(k.substring("advanced.".length()));
        return keys;
    }

    public static void setAdvanced(boolean serverSide, String keyWithoutPrefix, String value) throws IOException {
        Path file = serverSide ? serverFile() : clientFile();
        Map<String, String> next = new LinkedHashMap<>(serverSide ? serverProps : clientProps);
        String full = keyWithoutPrefix.startsWith("advanced.") ? keyWithoutPrefix : "advanced." + keyWithoutPrefix;
        if (value == null || value.trim().isEmpty()) next.remove(full);
        else next.put(full, value.trim());
        writeMap(file, next, "AschersLink advanced overrides");
        if (serverSide) serverProps = next; else clientProps = next;
        applyKeel();
    }

    /** Clears only advanced.* entries on one side; returns a snapshot for 3-second undo. */
    public static Map<String, String> resetAdvanced(boolean serverSide) throws IOException {
        Map<String, String> previous = new LinkedHashMap<>(serverSide ? serverProps : clientProps);
        Map<String, String> next = new LinkedHashMap<>(previous);
        next.keySet().removeIf(k -> k.startsWith("advanced."));
        writeMap(serverSide ? serverFile() : clientFile(), next, "AschersLink advanced overrides");
        if (serverSide) serverProps = next; else clientProps = next;
        applyKeel();
        Map<String, String> onlyAdvanced = new TreeMap<>();
        for (Map.Entry<String, String> e : previous.entrySet()) {
            if (e.getKey().startsWith("advanced.")) onlyAdvanced.put(e.getKey(), e.getValue());
        }
        return onlyAdvanced;
    }

    public static void restoreAdvanced(boolean serverSide, Map<String, String> snapshot) throws IOException {
        Map<String, String> next = new LinkedHashMap<>(serverSide ? serverProps : clientProps);
        next.keySet().removeIf(k -> k.startsWith("advanced."));
        next.putAll(snapshot);
        writeMap(serverSide ? serverFile() : clientFile(), next, "AschersLink advanced overrides");
        if (serverSide) serverProps = next; else clientProps = next;
        applyKeel();
    }

    public static void setViewDistance(int viewDistance) {
        try {
            Class<?> mcServer = Class.forName("net.minecraft.server.MinecraftServer");
            Object server = mcServer.getMethod("func_71276_C").invoke(null);
            if (server == null) return;
            Object cm = mcServer.getMethod("func_71203_ab").invoke(server);
            cm.getClass().getMethod("func_152611_a", int.class).invoke(cm, Math.max(3, Math.min(20, viewDistance)));
        } catch (Throwable ignored) {
            // Server not running.
        }
    }

    public static int viewDistance() {
        try {
            Class<?> mcServer = Class.forName("net.minecraft.server.MinecraftServer");
            Object server = mcServer.getMethod("func_71276_C").invoke(null);
            if (server == null) return 10;
            Object cm = mcServer.getMethod("func_71203_ab").invoke(server);
            Field f = dev.ascherslink.legacy.util.Reflects.field(cm, "field_72402_d");
            f.setAccessible(true);
            return f.getInt(cm);
        } catch (Throwable ignored) {
            return 10;
        }
    }

    public static int fccLevel() { return advancedInt("fcc.level", 6, 1, 12); }

    public static Properties buildKeelProperties() {
        Properties upstream = rawUpstreamDefaults();
        Properties props = defaults();
        Properties explicit = readKeelExplicit();
        for (String name : explicit.stringPropertyNames()) {
            // KeelConfig.load writes a full upstream-default keel.properties on first run; values equal to
            // upstream defaults are NOT explicit user choices and must not mask our tuned AUTO defaults.
            String upVal = upstream.getProperty(name);
            String exVal = explicit.getProperty(name);
            if (upVal == null || !upVal.equals(exVal)) {
                props.setProperty(name, exVal);
            }
        }
        Map<String, String> merged = new TreeMap<>(clientProps);
        merged.putAll(serverProps);
        for (Map.Entry<String, String> e : merged.entrySet()) {
            if (e.getKey().startsWith("advanced.")) {
                String key = e.getKey().substring("advanced.".length());
                if (props.getProperty(key) != null) props.setProperty(key, e.getValue());
            }
        }
        props.setProperty("chunkCache.persistent", Boolean.toString(persistentChunks()));
        return props;
    }

    private static Properties rawUpstreamDefaults() {
        ensureReflection();
        try {
            Object def = KeelConfig.LEGACY_DEFAULTS;
            return (Properties) toProperties.invoke(def);
        } catch (ReflectiveOperationException failure) {
            return new Properties();
        }
    }

    private static Properties defaults() {
        Properties props = rawUpstreamDefaults();
        for (Map.Entry<String, String> e : AUTO_OVERRIDES.entrySet()) {
            props.setProperty(e.getKey(), e.getValue());
        }
        return props;
    }

    private static Properties readKeelExplicit() {
        Properties p = new Properties();
        Path file = gameDir().resolve("config/keel.properties");
        if (!Files.exists(file)) return p;
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        } catch (IOException ignored) {
            // Ignore unreadable file.
        }
        return p;
    }

    public static void applyKeel() {
        try {
            ensureReflection();
            KeelConfig fresh = (KeelConfig) keelCtor.newInstance(buildKeelProperties());
            legacyConfigField.set(null, fresh);
            Path traceDir = gameDir().resolve("keel/traces");
            ConnectionMetrics.TraceSettings ts = new ConnectionMetrics.TraceSettings(
                    traceDir, (long) fresh.traceMaxMegabytes() << 20);
            ConnectionMetrics.setAutoTrace(fresh.traceEnabled() ? ts : null);
        } catch (Throwable failure) {
            System.err.println("[AschersLink] Failed to apply KeelConfig snapshot: " + failure);
        }
    }

    public static String getEffectiveKeel(String key) {
        String v = buildKeelProperties().getProperty(key);
        return v == null ? "" : v;
    }

    public static List<String> advancedSummaryLines(boolean serverSide) {
        List<String> lines = new ArrayList<>();
        Map<String, String> ov = overrides(serverSide);
        if (ov.isEmpty()) {
            lines.add("0 项自定义覆盖（全部 AUTO）");
            return lines;
        }
        lines.add(ov.size() + " 项自定义覆盖");
        for (Map.Entry<String, String> e : ov.entrySet()) {
            lines.add(e.getKey().substring(9) + " = " + e.getValue());
        }
        return lines;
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

    private static void ensureReflection() {
        if (keelCtor != null) return;
        try {
            toProperties = KeelConfig.class.getDeclaredMethod("toProperties");
            toProperties.setAccessible(true);
            keelCtor = KeelConfig.class.getDeclaredConstructor(Properties.class);
            keelCtor.setAccessible(true);
            legacyConfigField = LegacyNetwork.class.getDeclaredField("config");
            legacyConfigField.setAccessible(true);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Keel reflection setup failed", failure);
        }
    }
}
