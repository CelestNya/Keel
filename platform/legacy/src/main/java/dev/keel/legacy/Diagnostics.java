package dev.keel.legacy;

import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.QuicStats;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.PacketCounter;
import dev.keel.netty.TrafficFormat;
import dev.keel.netty.chunk.ChunkStats;
import dev.keel.netty.play.PayloadCache;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/** Shared command output. Loader adapters enforce permissions before calling this class. */
public final class Diagnostics {
    public static final List<String> COMMANDS = Arrays.asList("status", "stats", "diagnose", "chunks", "performance", "payloads", "packets", "trace");
    public static final List<String> TRACE = Arrays.asList("start", "stop", "status");
    public static final List<String> PACKETS = Arrays.asList("sent", "received");

    private Diagnostics() {}

    public static int run(String cmd, String arg, Object server, Consumer<String> reply) {
        List<LegacyPackets> live = new ArrayList<>(StreamTotals.servers);
        List<ConnectionMetrics> metrics = new ArrayList<>();
        for (LegacyPackets p : live) metrics.add(p.metrics);
        if (cmd.equals("trace")) {
            if (arg.equals("start") || arg.equals("stop")) {
                boolean start = arg.equals("start");
                ConnectionMetrics.setAutoTrace(start ? LegacyNetwork.traces : null);
                for (ConnectionMetrics m : metrics) {
                    if (start) m.startTrace(LegacyNetwork.traces);
                    else m.stopTrace();
                }
            }
            String count = arg.equals("start") || arg.equals("stop") ? "change queued for " + metrics.size()
                    : metrics.stream().filter(ConnectionMetrics::tracing).count() + " recording";
            reply.accept("Keel trace: " + (ConnectionMetrics.autoTrace() == null ? "off" : "on")
                    + " | " + count + " | " + LegacyNetwork.traces.directory());
        } else if (cmd.equals("status")) {
            int quic = 0, tcp = 0;
            for (ConnectionMetrics m : metrics) {
                if (m.quic() != null) quic++;
                else if (m.optimized()) tcp++;
            }
            reply.accept("Keel " + NativeLibrary.classifier() + " | native: " + (NativeLibrary.isAvailable() ? "loaded" : "unavailable")
                    + " | QUIC UDP: " + (LegacyNetwork.settings().quicEnabled() ? LegacyNetwork.ports : "disabled") + " | Keel TCP: "
                    //? if launchwrapper {
                    /*+ (NativeLibrary.isAvailable() && LegacyNetwork.settings().tcpEnabled()
                    && LegacyNetwork.settings().chunkCacheEnabled() ? "Forge terrain + Zstd" : "disabled"));
                    *///?} else {
                    + (NativeLibrary.isAvailable() && LegacyNetwork.settings().tcpEnabled() ? "enabled" : "disabled"));
                    //?}
            reply.accept("Remote connections: QUIC " + quic + " | Keel TCP " + tcp + " | Vanilla TCP " + (metrics.size() - quic - tcp));
        } else if (cmd.equals("packets") || cmd.equals("payloads")) {
            boolean payloads = cmd.equals("payloads");
            Map<String, long[]> totals = payloads ? new HashMap<>() : ConnectionMetrics.aggregateWithClosed(metrics, true);
            if (payloads) for (LegacyPackets p : live) {
                PayloadCache cache = p.metrics.payloadCache();
                if (cache != null) reply.accept(p.player + " | " + cache.hits() + " payload references, "
                        + TrafficFormat.bytes(cache.saved()) + " saved before zstd, offer " + TrafficFormat.bytes(cache.uploaded()));
                for (PacketCounter counter : p.metrics.payloads()) {
                    long[] total = totals.computeIfAbsent(counter.type(), key -> new long[4]);
                    total[0] += counter.sentPackets() + counter.receivedPackets();
                    total[1] += counter.sentBytes() + counter.receivedBytes();
                    total[2] += counter.sentBytes();
                    total[3] += counter.receivedBytes();
                }
            }
            int offset = !payloads && arg.equals("received") ? 2 : 0;
            long bytes = totals.values().stream().mapToLong(v -> v[offset + 1]).sum();
            reply.accept("Keel " + cmd + " " + (payloads ? "(live, tx / rx)" : (offset == 2 ? "received" : "sent")
                    + ", " + TrafficFormat.bytes(bytes) + " uncompressed since startup"));
            totals.entrySet().stream().filter(e -> e.getValue()[offset] > 0)
                    .sorted((a, b) -> Long.compare(b.getValue()[offset + 1], a.getValue()[offset + 1])).limit(12)
                    .forEach(e -> {
                        long[] v = e.getValue();
                        reply.accept(e.getKey() + ": " + v[offset] + " packets, " + (payloads
                                ? TrafficFormat.bytes(v[2]) + " / " + TrafficFormat.bytes(v[3])
                                : TrafficFormat.bytes(v[offset + 1]) + " (" + TrafficFormat.percent(v[offset + 1], bytes) + ")"));
                    });
            return (int) totals.values().stream().filter(v -> v[offset] > 0).count();
        } else if (COMMANDS.contains(cmd)) {
            reply.accept("Keel: " + live.size() + " remote connection(s)" + tickTime(server));
            for (LegacyPackets p : live) {
                ConnectionMetrics m = p.metrics;
                long age = System.currentTimeMillis() - m.openedMillis();
                QuicStats q = m.quicStats();
                ChunkStats chunks = m.chunkStats();
                String prefix = p.player + " [" + m.transport() + "] ";
                if (cmd.equals("stats") || cmd.equals("diagnose")) {
                    double seconds = Math.max(1, age / 1000.0);
                    reply.accept(prefix + TrafficFormat.duration(age) + " rx " + TrafficFormat.bytes(m.streamBytesReceived())
                            + " (" + TrafficFormat.rate(m.streamBytesReceived() / seconds) + ") tx " + TrafficFormat.bytes(m.streamBytesSent())
                            + " (" + TrafficFormat.rate(m.streamBytesSent() / seconds) + ")" + (q == null ? "" : " | " + TrafficFormat.quic(q)
                            + " udp tx " + TrafficFormat.bytes(q.udpBytesSent())) + (m.tracing() ? " | REC" : ""));
                }
                if (!cmd.equals("performance")) {
                    reply.accept(prefix + "first chunk " + (m.firstChunkMillis() < 0 ? "pending" : m.firstChunkMillis() + " ms")
                            + " | " + (chunks == null ? "cache off" :
                            chunks.packets() + " transformed | " + TrafficFormat.chunks(chunks)));
                    if (!cmd.equals("stats") && chunks != null && chunks.packets() > 0) {
                        reply.accept(prefix + String.format(Locale.ROOT, "transform %.1f us avg / %.1f us peak, %d shared ranges",
                                chunks.transformNanos() / 1e3 / chunks.packets(), chunks.peakTransformNanos() / 1e3, chunks.sharedRanges()));
                    }
                }
                if (cmd.equals("performance") || cmd.equals("diagnose")) {
                    reply.accept(prefix + String.format(Locale.ROOT, "encode %.1f us avg / %.1f us peak (%d) | decode %.1f us avg (%d)",
                            m.encodeNanos() / 1e3 / Math.max(1, m.encodeBatches()), m.peakEncodeNanos() / 1e3, m.encodeBatches(),
                            m.decodeNanos() / 1e3 / Math.max(1, m.decodeBatches()), m.decodeBatches())
                            + (q == null ? "" : " | " + TrafficFormat.quic(q) + " queued " + TrafficFormat.bytes(q.queuedBytes())));
                }
            }
        } else reply.accept("/keel " + String.join(" | ", COMMANDS));
        return live.size();
    }

    private static String tickTime(Object server) {
        if (server == null) return "";
        try {
            //? if fabric {
            /*long[] times = (long[]) LegacyNetwork.field(server, "field_4573");
            *///?} else {
            long[] times = (long[]) LegacyNetwork.field(server, "field_71311_j");
            //?}
            return String.format(Locale.ROOT, " | server mean %.2f ms/tick", Arrays.stream(times).filter(t -> t > 0).average().orElse(0) / 1e6);
        } catch (ReflectiveOperationException | ClassCastException ignored) {
            return "";
        }
    }
}
