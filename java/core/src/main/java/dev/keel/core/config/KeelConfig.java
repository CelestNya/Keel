package dev.keel.core.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

/**
 * Immutable user configuration, stored as {@code config/keel.properties}.
 *
 * <p>A properties file keeps the loader-independent code free of JSON/TOML libraries,
 * which differ between Minecraft versions.
 */
public final class KeelConfig {
    /** Configuration with every option at its default value. */
    public static final KeelConfig DEFAULTS = new KeelConfig(new Properties(), true);
    public static final KeelConfig LEGACY_DEFAULTS = legacyDefaults();

    private static KeelConfig legacyDefaults() {
        Properties properties = new Properties();
        // A smaller window offsets the level 6 workspace on Java 8 clients.
        properties.setProperty("compression.level", "6");
        properties.setProperty("compression.windowLog", "20");
        return new KeelConfig(properties, false);
    }

    private final boolean serverTrafficSupported;
    private final boolean quicEnabled;
    private final boolean tcpEnabled;
    private final int quicPort;
    private final String congestion;
    private final int resumeGraceSeconds;
    private final int quicTimeoutMillis;
    private final int tcpDelayMillis;
    private final boolean chunkCacheEnabled;
    private final boolean persistentChunks;
    private final boolean chunkDeltas;
    private final boolean prioritizeChunks;
    private final boolean flightDeferral;
    private final boolean interactionAware;
    private final int interactionHoldMillis;
    private final int targetQueueMillis;
    private final boolean heightmaps;
    private final boolean chunkRetention;
    private final boolean adaptiveCompression;
    private final boolean playCompression;
    private final boolean regionalOffers;
    private final Set<String> publicChannels;
    private final int compressionLevel;
    private final int compressionWindowLog;
    private final int maxPeerWindowLog;
    private final boolean traceEnabled;
    private final int traceMaxMegabytes;

    private KeelConfig(Properties properties, boolean serverTrafficSupported) {
        this.serverTrafficSupported = serverTrafficSupported;
        this.quicEnabled = Boolean.parseBoolean(properties.getProperty("quic.enabled", "true"));
        this.tcpEnabled = Boolean.parseBoolean(properties.getProperty("tcp.enabled", "true"));
        this.quicPort = intValue(properties, "quic.port", 0, 0, 65535);
        this.congestion = properties.getProperty("quic.congestion",
                CongestionControl.DEFAULT.name().toLowerCase(Locale.ROOT));
        this.resumeGraceSeconds = intValue(properties, "quic.resumeGraceSeconds", 15, 0, 15);
        this.quicTimeoutMillis = intValue(properties, "connect.quicTimeoutMillis", 1500, 100, 30000);
        this.tcpDelayMillis = intValue(properties, "connect.tcpDelayMillis", 250, 0, 30000);
        this.chunkCacheEnabled = Boolean.parseBoolean(properties.getProperty("chunkCache.enabled", "true"));
        this.chunkDeltas = Boolean.parseBoolean(properties.getProperty("chunkCache.delta", "true"));
        this.persistentChunks = Boolean.parseBoolean(properties.getProperty("chunkCache.persistent", "true"));
        this.prioritizeChunks = Boolean.parseBoolean(properties.getProperty("chunks.prioritize", "true"));
        flightDeferral = Boolean.parseBoolean(properties.getProperty("chunks.flightDeferral", "true"));
        interactionAware = Boolean.parseBoolean(properties.getProperty("chunks.interactionAware", "true"));
        interactionHoldMillis = intValue(properties, "chunks.interactionHoldMillis", 500, 50, 3000);
        targetQueueMillis = intValue(properties, "chunks.targetQueueMillis", 40, 10, 200);
        heightmaps = Boolean.parseBoolean(properties.getProperty("chunkCache.heightmaps", "true"));
        chunkRetention = Boolean.parseBoolean(properties.getProperty("chunkCache.retention", "true"));
        adaptiveCompression = Boolean.parseBoolean(properties.getProperty("compression.adaptive", "false"));
        this.playCompression = Boolean.parseBoolean(properties.getProperty("compression.play", "true"));
        regionalOffers = Boolean.parseBoolean(properties.getProperty("chunkCache.regionalOffers", "true"));
        Set<String> channels = new LinkedHashSet<>();
        for (String entry : properties.getProperty("payloadCache.channels", "").split(",")) {
            String name = entry.trim();
            if (channels.size() < 64 && name.length() <= 127 && (name.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
                    || name.matches("legacy:[A-Za-z0-9_.|:-]{1,20}"))) {
                channels.add(name);
            }
        }
        publicChannels = Collections.unmodifiableSet(channels);
        this.compressionLevel = intValue(properties, "compression.level", 3, -7, 19);
        this.compressionWindowLog = intValue(properties, "compression.windowLog", 22, 10, 27);
        this.maxPeerWindowLog = intValue(properties, "compression.maxPeerWindowLog", 24, 10, 27);
        this.traceEnabled = Boolean.parseBoolean(properties.getProperty("trace.enabled", "false"));
        this.traceMaxMegabytes = intValue(properties, "trace.maxMegabytes", 512, 1, 65536);
    }

    /** Loads {@code file}, writing a file with defaults first if it does not exist. */
    public static KeelConfig load(Path file) throws IOException {
        return load(file, DEFAULTS);
    }

    /** Keep explicit compression settings when upgrading an existing Java 8 installation. */
    public static KeelConfig loadLegacy(Path file) throws IOException {
        return load(file, LEGACY_DEFAULTS);
    }

    private static KeelConfig load(Path file, KeelConfig defaults) throws IOException {
        Properties properties = defaults.toProperties();
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                properties.load(in);
            }
        } else {
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                properties.store(out, "Keel configuration");
            }
        }
        return new KeelConfig(properties, defaults.serverTrafficSupported);
    }

    /** For protocols that support stream compression but have different packet layouts. */
    public KeelConfig streamOnly() {
        Properties properties = toProperties();
        properties.setProperty("chunkCache.enabled", "false");
        properties.setProperty("compression.play", "false");
        return new KeelConfig(properties, serverTrafficSupported);
    }

    /** Only platforms with operator checks and server aggregation can negotiate the traffic feed. */
    public boolean serverTrafficSupported() {
        return serverTrafficSupported;
    }

    /** Whether to listen for and attempt QUIC connections. */
    public boolean quicEnabled() {
        return quicEnabled;
    }

    /** Offer Keel compression on TCP; never disables the vanilla listener. */
    public boolean tcpEnabled() {
        return tcpEnabled;
    }

    /** UDP port for QUIC; {@code 0} means the same port as the TCP listener. */
    public int quicPort() {
        return quicPort;
    }

    /** Congestion controller name: {@code cubic}, {@code bbr} or {@code newreno}. */
    public String congestion() {
        return congestion;
    }

    /** Extra time after physical connection loss. Zero disables stream recovery. */
    public int resumeGraceSeconds() {
        return resumeGraceSeconds;
    }

    /** QUIC head start before racing TCP. An earlier QUIC failure starts TCP immediately. */
    public int tcpDelayMillis() {
        return tcpDelayMillis;
    }

    /** Deadline for QUIC negotiation, including the Keel hello. */
    public int quicTimeoutMillis() {
        return quicTimeoutMillis;
    }

    /** Offer session-local chunk deduplication on Keel connections. */
    public boolean chunkCacheEnabled() {
        return chunkCacheEnabled;
    }

    /** Keep a bounded history on the server to send sparse terrain edits. */
    public boolean chunkDeltas() {
        return chunkCacheEnabled && chunkDeltas;
    }

    /** Allow the client to retain terrain and lighting across logins. */
    public boolean persistentChunks() {
        return chunkCacheEnabled && persistentChunks;
    }

    /** Rank pending chunks before vanilla builds the next batch. */
    public boolean prioritizeChunks() {
        return prioritizeChunks;
    }

    public boolean flightDeferral() { return prioritizeChunks && flightDeferral; }
    public boolean interactionAware() { return prioritizeChunks && interactionAware; }
    public int interactionHoldMillis() { return interactionHoldMillis; }
    public int targetQueueMillis() { return targetQueueMillis; }
    public boolean heightmaps() { return chunkCacheEnabled && heightmaps; }
    public boolean chunkRetention() { return chunkCacheEnabled && chunkRetention; }
    public boolean adaptiveCompression() { return chunkCacheEnabled && adaptiveCompression; }
    public boolean regionalOffers() { return chunkCacheEnabled && regionalOffers; }
    public Set<String> publicChannels() { return publicChannels; }

    /** Offer lossless clientbound entity and light updates on Keel connections. */
    public boolean playCompression() {
        return playCompression;
    }

    /** zstd level used for outgoing frames. */
    public int compressionLevel() {
        return compressionLevel;
    }

    /** zstd window size (log2) used for outgoing frames. */
    public int compressionWindowLog() {
        return compressionWindowLog;
    }

    /** Largest zstd window (log2) a peer may make us allocate. */
    public int maxPeerWindowLog() {
        return maxPeerWindowLog;
    }

    /** Whether to record a packet trace of every remote connection from startup. */
    public boolean traceEnabled() {
        return traceEnabled;
    }

    /** Size limit of each trace file in MiB; recording stops when it is reached. */
    public int traceMaxMegabytes() {
        return traceMaxMegabytes;
    }

    Properties toProperties() {
        Properties properties = new Properties();
        properties.setProperty("quic.enabled", Boolean.toString(quicEnabled));
        properties.setProperty("tcp.enabled", Boolean.toString(tcpEnabled));
        properties.setProperty("quic.port", Integer.toString(quicPort));
        properties.setProperty("quic.congestion", congestion);
        properties.setProperty("quic.resumeGraceSeconds", Integer.toString(resumeGraceSeconds));
        properties.setProperty("connect.quicTimeoutMillis", Integer.toString(quicTimeoutMillis));
        properties.setProperty("connect.tcpDelayMillis", Integer.toString(tcpDelayMillis));
        properties.setProperty("chunkCache.enabled", Boolean.toString(chunkCacheEnabled));
        properties.setProperty("chunkCache.delta", Boolean.toString(chunkDeltas));
        properties.setProperty("chunkCache.persistent", Boolean.toString(persistentChunks));
        properties.setProperty("chunks.prioritize", Boolean.toString(prioritizeChunks));
        properties.setProperty("chunks.flightDeferral", Boolean.toString(flightDeferral));
        properties.setProperty("chunks.interactionAware", Boolean.toString(interactionAware));
        properties.setProperty("chunks.interactionHoldMillis", Integer.toString(interactionHoldMillis));
        properties.setProperty("chunks.targetQueueMillis", Integer.toString(targetQueueMillis));
        properties.setProperty("chunkCache.heightmaps", Boolean.toString(heightmaps));
        properties.setProperty("chunkCache.retention", Boolean.toString(chunkRetention));
        properties.setProperty("compression.adaptive", Boolean.toString(adaptiveCompression));
        properties.setProperty("compression.play", Boolean.toString(playCompression));
        properties.setProperty("chunkCache.regionalOffers", Boolean.toString(regionalOffers));
        properties.setProperty("payloadCache.channels", String.join(",", publicChannels));
        properties.setProperty("compression.level", Integer.toString(compressionLevel));
        properties.setProperty("compression.windowLog", Integer.toString(compressionWindowLog));
        properties.setProperty("compression.maxPeerWindowLog", Integer.toString(maxPeerWindowLog));
        properties.setProperty("trace.enabled", Boolean.toString(traceEnabled));
        properties.setProperty("trace.maxMegabytes", Integer.toString(traceMaxMegabytes));
        return properties;
    }

    private static int intValue(Properties properties, String key, int fallback, int min, int max) {
        String raw = properties.getProperty(key);
        if (raw == null) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return value < min || value > max ? fallback : value;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
