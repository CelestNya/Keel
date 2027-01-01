package dev.ascherslink.legacy.link;

import dev.ascherslink.legacy.config.AsConfig;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Short-lived handoff table from GuiConnecting to LegacyNetwork.connect plus persistent link memory.
 * MOTD/LAN ping never enters GuiConnecting, so server-list pings never receive a UDP endpoint.
 */
public final class ConnectRegistry {
    private static final long TTL_MILLIS = 120_000L;
    // Transient UDP loss / NAT punch hiccups must not ban QUIC for a day. Only three consecutive
    // QUIC misses mark TCP preference, and that memory expires after 10 minutes without renewal.
    private static final long TCP_MEMORY_MILLIS = 10L * 60 * 1000;
    private static final int TCP_MEMORY_FAIL_THRESHOLD = 3;
    private static final Map<String, Integer> CONSECUTIVE_FAILS = new ConcurrentHashMap<>();

    private static final class Entry {
        final String mainKey;
        final String udpText;
        final InetSocketAddress udpAddress;
        final long expireAt;

        Entry(String mainKey, String udpText, InetSocketAddress udpAddress, long expireAt) {
            this.mainKey = mainKey;
            this.udpText = udpText;
            this.udpAddress = udpAddress;
            this.expireAt = expireAt;
        }
    }

    private static final Map<String, Entry> ROUTES = new ConcurrentHashMap<>();
    /**
     * Per-attempt route: beginConnect runs on the GUI thread right before GuiConnecting spawns
     * its worker thread, so the worker inherits exactly this attempt's entry. An overlapping
     * second beginConnect overwrites ROUTES for the main address but must never re-point the
     * earlier worker at its endpoint or outcome.
     */
    private static final InheritableThreadLocal<Entry> ATTEMPT = new InheritableThreadLocal<>();
    private static volatile Properties memory = new Properties();
    private static volatile boolean memoryLoaded;

    public static final class RouteDecision {
        public final String mainKey;
        public final InetSocketAddress udpAddress;
        public final String udpText;
        public final boolean preferTcp;

        RouteDecision(String mainKey, InetSocketAddress udpAddress, String udpText, boolean preferTcp) {
            this.mainKey = mainKey;
            this.udpAddress = udpAddress;
            this.udpText = udpText;
            this.preferTcp = preferTcp;
        }
    }

    private ConnectRegistry() {}

    /** Called from GuiConnecting.func_146367_a entry (client thread, before GuiConnecting$1 starts). */
    public static void beginConnect(String host, int port, String serverDataIp, String serverDataUdp) {
        if (host == null || port < 1) return;
        String mainKey = UdpTargets.mainKey(host, port);
        String udpText = null;

        if (serverDataIp != null && !serverDataIp.trim().isEmpty()) {
            String[] parts = UdpTargets.splitMain(serverDataIp);
            String sdHost = parts[0];
            int sdPort = Integer.parseInt(parts[1]);
            boolean sameTarget = (sdHost.equalsIgnoreCase(host) || sdHost.equalsIgnoreCase(stripIpv6Brackets(host)))
                    && (sdPort == port || sdPort == 25565);
            if (sameTarget && serverDataUdp != null && !serverDataUdp.trim().isEmpty()) {
                udpText = serverDataUdp.trim();
            }
        }
        if (udpText == null) {
            String remembered = AsConfig.getDirectUdp(mainKey);
            if (remembered != null && !remembered.trim().isEmpty()) udpText = remembered.trim();
        }

        InetSocketAddress udpAddress = null;
        String effectiveText = udpText;
        if (udpText != null) {
            try {
                UdpTargets.Parsed parsed = UdpTargets.parse(udpText, host, port);
                if (parsed != null) {
                    udpAddress = new InetSocketAddress(parsed.host, parsed.port);
                    if (udpAddress.isUnresolved()) {
                        // Try DNS once; keep unresolved out of route table.
                        udpAddress = null;
                        effectiveText = null;
                    }
                } else {
                    effectiveText = null;
                }
            } catch (IllegalArgumentException invalid) {
                udpAddress = null;
                effectiveText = null;
            }
        }
        // Resolve asynchronously outside Netty loop already (caller is GuiConnecting thread).
        Entry fresh = new Entry(mainKey, effectiveText, udpAddress, System.currentTimeMillis() + TTL_MILLIS);
        ATTEMPT.set(fresh);
        ROUTES.put(mainKey, fresh);
    }

    private static String stripIpv6Brackets(String h) {
        return h.startsWith("[") && h.endsWith("]") ? h.substring(1, h.length() - 1) : h;
    }

    /** Consulted inside LegacyNetwork.connect (called on GuiConnecting$1 thread for game joins). */
    public static RouteDecision decide(java.net.InetAddress address, int port) {
        if (address == null) return new RouteDecision("", null, null, false);
        long now = System.currentTimeMillis();
        Entry attempt = ATTEMPT.get();
        if (attempt != null && attempt.expireAt >= now) return decision(attempt, now);
        String mainKey = UdpTargets.mainKey(address.getHostName(), port);
        Entry entry = ROUTES.get(mainKey);
        if (entry == null) {
            mainKey = UdpTargets.mainKey(address.getHostAddress(), port);
            entry = ROUTES.get(mainKey);
        }
        if (entry != null) mainKey = entry.mainKey;
        if (entry == null || entry.expireAt < now) return new RouteDecision(mainKey, null, null, false);
        return decision(entry, now);
    }

    private static RouteDecision decision(Entry entry, long now) {
        boolean preferTcp = isTcpPreferred(memoryKey(entry.mainKey, entry.udpText));
        return new RouteDecision(entry.mainKey, entry.udpAddress, entry.udpText, preferTcp);
    }

    /** Called from the worker after the connection attempt resolves; synchronized so concurrent
     * completions cannot overwrite each other's read-modify-persist of the shared memory. */
    public static synchronized void recordOutcome(String mainKey, String udpText, boolean quicSuccess) {
        if (mainKey == null || mainKey.isEmpty()) return;
        loadMemory();
        String key = memoryKey(mainKey, udpText);
        Properties next = copyMemory();
        boolean dirty = false;
        if (quicSuccess) {
            CONSECUTIVE_FAILS.remove(key);
            if (next.remove("tcpOnlyUntil." + key) != null) dirty = true;
        } else {
            int fails = CONSECUTIVE_FAILS.merge(key, 1, Integer::sum);
            if (fails >= TCP_MEMORY_FAIL_THRESHOLD) {
                CONSECUTIVE_FAILS.remove(key);
                next.setProperty("tcpOnlyUntil." + key,
                        Long.toString(System.currentTimeMillis() + TCP_MEMORY_MILLIS));
                dirty = true;
            }
        }
        if (dirty) persist(next);
    }

    /**
     * Link memory is scoped to the pair (main address, optional UDP acceleration endpoint), so a
     * fallback observed for one server or one explicit endpoint never demotes QUIC elsewhere.
     * The endpoint part is the canonical parsed spelling (lowercase host, explicit port) so
     * equivalent spellings of the same socket share one persisted preference.
     */
    private static String memoryKey(String mainKey, String udpText) {
        if (udpText == null) return mainKey;
        String trimmed = udpText.trim();
        if (trimmed.isEmpty()) return mainKey;
        int colon = mainKey.lastIndexOf(':');
        int defaultPort = colon > 0 ? defaultPort(mainKey.substring(colon + 1)) : 25565;
        try {
            UdpTargets.Parsed p = UdpTargets.parse(trimmed, "", defaultPort);
            if (p != null) return mainKey + "|" + p.host.toLowerCase(Locale.ROOT) + ":" + p.port;
        } catch (IllegalArgumentException invalid) {
            // beginConnect never stores unparseable endpoint text; keep the raw spelling.
        }
        return mainKey + "|" + trimmed.toLowerCase(Locale.ROOT);
    }

    private static int defaultPort(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException bad) {
            return 25565;
        }
    }

    private static boolean isTcpPreferred(String key) {
        loadMemory();
        String raw = memory.getProperty("tcpOnlyUntil." + key);
        if (raw == null) return false;
        try {
            return Long.parseLong(raw) > System.currentTimeMillis();
        } catch (NumberFormatException bad) {
            return false;
        }
    }

    public static void clearMemory() {
        CONSECUTIVE_FAILS.clear();
        persist(new Properties());
    }

    public static int memoryCount() {
        loadMemory();
        int n = 0;
        for (String k : memory.stringPropertyNames()) {
            if (k.startsWith("tcpOnlyUntil.")) {
                try {
                    if (Long.parseLong(memory.getProperty(k)) > System.currentTimeMillis()) n++;
                } catch (NumberFormatException ignored) {
                    // Skip bad entry.
                }
            }
        }
        return n;
    }

    private static synchronized void loadMemory() {
        if (memoryLoaded) return;
        memoryLoaded = true;
        memory = readProps(file());
    }

    private static Properties copyMemory() {
        Properties p = new Properties();
        p.putAll(memory);
        return p;
    }

    private static Properties readProps(Path file) {
        Properties p = new Properties();
        if (!Files.exists(file)) return p;
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        } catch (IOException ignored) {
            // Ignore unreadable cache.
        }
        return p;
    }

    private static synchronized void persist(Properties next) {
        memory = next;
        memoryLoaded = true;
        Path file = file();
        try {
            Files.createDirectories(file.getParent());
            Path part = file.resolveSibling("ascherslink-linkcache.properties.part");
            try (OutputStream out = Files.newOutputStream(part)) {
                next.store(out, "AschersLink link transport memory");
            }
            try {
                Files.move(part, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            // Memory map remains valid for this session.
        }
    }

    private static Path file() {
        return AsConfig.gameDir().resolve("config/ascherslink-linkcache.properties");
    }
}
