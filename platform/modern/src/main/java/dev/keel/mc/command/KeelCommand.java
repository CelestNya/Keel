package dev.keel.mc.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.QuicStats;
import dev.keel.mc.KeelMod;
import dev.keel.mc.chunk.TerrainSource;
import dev.keel.mc.mixin.ConnectionAccessor;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.ServerMetrics;
import dev.keel.netty.TrafficFormat;
import dev.keel.netty.chunk.ChunkStats;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.chat.Component;
//? if !configuration {
/*import net.minecraft.server.network.ServerGamePacketListenerImpl;
*///?} else {
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
//?}
import net.minecraft.server.network.ServerConnectionListener;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code /keel status | stats | packets [sent|received] | trace start|stop|status}.
 *
 * <p>Reports server-side measurements of every remote connection.
 */
public final class KeelCommand {
    private static final int TOP_PACKETS = 12;

    private KeelCommand() {
    }

    private static LiteralArgumentBuilder<CommandSourceStack> diagnostic(String name) {
        var command = Commands.literal(name);
        //? if >=26.4 {
        /*command.requires(Commands.hasPermission(net.minecraft.commands.CommandPermissionLevels.LEVEL_GAMEMASTERS));
        *///?} else if >=1.21.11 {
        /*command.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS));
        *///?} else {
        command.requires(source -> source.hasPermission(Commands.LEVEL_GAMEMASTERS));
        //?}
        return command;
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("keel")
                .then(Commands.literal("gui")
                        // 26.4 serializes the command tree and only accepts permission predicates.
                        // getPlayerOrException still checks the caller at execution time.
                        //? if <26.4 {
                        .requires(source -> source.getEntity() instanceof net.minecraft.server.level.ServerPlayer)
                        //?}
                        .executes(ctx -> dev.keel.mc.config.ConfigServer.open(ctx.getSource())))
                .then(diagnostic("status").executes(ctx -> status(ctx.getSource())))
                .then(diagnostic("stats").executes(ctx -> stats(ctx.getSource())))
                .then(diagnostic("diagnose").executes(ctx -> report(ctx.getSource(), true, true)))
                .then(diagnostic("chunks").executes(ctx -> report(ctx.getSource(), true, false)))
                .then(diagnostic("performance").executes(ctx -> report(ctx.getSource(), false, true)))
                .then(diagnostic("payloads").executes(ctx -> payloads(ctx.getSource())))
                .then(diagnostic("packets")
                        .executes(ctx -> packets(ctx.getSource(), true))
                        .then(Commands.literal("sent").executes(ctx -> packets(ctx.getSource(), true)))
                        .then(Commands.literal("received").executes(ctx -> packets(ctx.getSource(), false))))
                .then(Commands.literal("trace")
                        //? if >=26.4 {
                        /*.requires(Commands.hasPermission(net.minecraft.commands.CommandPermissionLevels.LEVEL_OWNERS))
                        *///?} else if >=1.21.11 {
                        /*.requires(Commands.hasPermission(Commands.LEVEL_OWNERS))
                        *///?} else {
                        .requires(source -> source.hasPermission(Commands.LEVEL_OWNERS))
                        //?}
                        .then(Commands.literal("start").executes(ctx -> traceStart(ctx.getSource())))
                        .then(Commands.literal("stop").executes(ctx -> traceStop(ctx.getSource())))
                        .then(Commands.literal("status").executes(ctx -> traceStatus(ctx.getSource())))));
    }

    private static int status(CommandSourceStack source) {
        var listener = source.getServer().getConnection();
        var settings = KeelMod.config();
        boolean loaded = NativeLibrary.isAvailable();
        String ports = listener == null ? "[]" : ((TerrainSource) listener).keel$udpPorts();
        reply(source, "Keel " + NativeLibrary.classifier() + " | native: " + (loaded ? "loaded" : "unavailable")
                + " | QUIC UDP: " + (settings.quicEnabled() ? ports : "disabled")
                + " | Keel TCP: " + (loaded && settings.tcpEnabled() ? "enabled" : "disabled"));
        int voicePort = listener == null ? 0 : ((TerrainSource) listener).keel$voicePort();
        if (voicePort > 0) reply(source, "Simple Voice Chat: kept separate UDP port " + voicePort);
        int quic = 0, enhanced = 0, vanilla = 0, extensions = 0;
        Map<String, Integer> fallbacks = new LinkedHashMap<>();
        for (ConnectionMetrics metrics : connections(source).keySet()) {
            if (metrics.quic() != null) {
                quic++;
                if (metrics.extensionEncryption()) extensions++;
            } else if (metrics.optimized()) {
                enhanced++;
            } else {
                vanilla++;
                String reason = metrics.tcpFallback();
                if (reason != null) fallbacks.merge(reason, 1, Integer::sum);
            }
        }
        reply(source, "Remote connections: QUIC " + quic + " | Keel TCP " + enhanced + " | Vanilla TCP " + vanilla);
        if (extensions > 0) reply(source, "QUIC encryption compatibility (Krypton/Pluto) active on " + extensions + " connection(s)");
        fallbacks.forEach((reason, count) -> reply(source, "Keel TCP skipped: " + reason + " (" + count + ")"));
        return quic + enhanced + vanilla;
    }

    private static int stats(CommandSourceStack source) {
        Map<ConnectionMetrics, String> connections = connections(source);
        reply(source, "Keel: " + connections.size() + " remote connection(s)");
        long now = System.currentTimeMillis();
        connections.forEach((metrics, name) -> {
            long seconds = Math.max(1, (now - metrics.openedMillis()) / 1000);
            StringBuilder line = new StringBuilder()
                    .append(name).append(" [").append(metrics.transport()).append("] ")
                    .append(TrafficFormat.duration(now - metrics.openedMillis()))
                    .append(" rx ").append(TrafficFormat.bytes(metrics.streamBytesReceived()))
                    .append(" (").append(TrafficFormat.rate((double) metrics.streamBytesReceived() / seconds)).append(")")
                    .append(" tx ").append(TrafficFormat.bytes(metrics.streamBytesSent()))
                    .append(" (").append(TrafficFormat.rate((double) metrics.streamBytesSent() / seconds)).append(")");
            QuicStats quic = metrics.quicStats();
            if (quic != null) {
                line.append(" | ").append(TrafficFormat.quic(quic))
                        .append(" udp tx ").append(TrafficFormat.bytes(quic.udpBytesSent()));
            }
            ChunkStats chunks = metrics.chunkStats();
            if (chunks != null && chunks.packets() > 0) {
                line.append(" | ").append(TrafficFormat.chunks(chunks));
            }
            if (metrics.tracing()) {
                line.append(" | REC");
            }
            reply(source, line.toString());
        });
        return connections.size();
    }

    private static int report(CommandSourceStack source, boolean chunks, boolean performance) {
        var live = connections(source);
        reply(source, String.format(Locale.ROOT, "Keel: %d live, server mean %.2f ms/tick", live.size(),
                //? if !ticknanos {
                /*source.getServer().getAverageTickTime()));
                *///?} else {
                source.getServer().getAverageTickTimeNanos() / 1e6));
                //?}
        live.forEach((m, player) -> {
            String prefix = player + " [" + m.transport() + "] ";
            if (performance) {
                var path = m.quicStats();
                reply(source, prefix + String.format(Locale.ROOT,
                        "stream write %.1f us avg / %.1f us max (%d), read %.1f us avg (%d)",
                        m.encodeNanos() / 1e3 / Math.max(1, m.encodeBatches()), m.peakEncodeNanos() / 1e3, m.encodeBatches(),
                        m.decodeNanos() / 1e3 / Math.max(1, m.decodeBatches()), m.decodeBatches())
                        + (path == null ? "" : " | " + TrafficFormat.quic(path) + " queued " + TrafficFormat.bytes(path.queuedBytes())));
            }
            if (chunks) {
                var stats = m.chunkStats();
                var batch = m.feedback();
                reply(source, prefix + "first chunk encoded " + (m.firstChunkMillis() < 0 ? "pending" : m.firstChunkMillis() + " ms")
                        + (batch == null ? "" : String.format(Locale.ROOT,
                        " | %d batches, %d pending chunks, %d limited ticks, ACK %.1f ms smoothed / %.1f ms peak, request %.1f/tick",
                        batch.batches(), batch.backlog(), batch.throttled(), batch.ackMicros() / 1e3, batch.peakMicros() / 1e3, batch.demand())));
                if (batch != null) reply(source, prefix + String.format(Locale.ROOT,
                        "tracking to ready %.1f ms avg / %.1f ms peak (%d), ready to selection %.1f ms avg / %.1f ms peak (%d)",
                        batch.readyMean() / 1e6, batch.readyPeak() / 1e6, batch.readySamples(),
                        batch.queueMean() / 1e6, batch.queuePeak() / 1e6, batch.queueSamples()));
                if (stats != null) reply(source, prefix + TrafficFormat.chunks(stats) + String.format(Locale.ROOT,
                        " | %,d chunks, transform %.1f us avg / %.1f us peak, %,d shared ranges",
                        stats.packets(), stats.transformNanos() / 1e3 / Math.max(1, stats.packets()),
                        stats.peakTransformNanos() / 1e3, stats.sharedRanges()));
            }
        });
        return live.size();
    }

    private static int payloads(CommandSourceStack source) {
        Map<String, long[]> totals = new LinkedHashMap<>();
        connections(source).forEach((m, player) -> {
            for (var p : m.payloads()) {
                long[] counts = totals.computeIfAbsent(p.type(), key -> new long[3]);
                counts[0] += p.sentBytes();
                counts[1] += p.receivedBytes();
                counts[2] += p.sentPackets() + p.receivedPackets();
            }
            var cache = m.payloadCache();
            if (cache != null) reply(source, player + " | " + cache.hits() + " payload references, "
                    + TrafficFormat.bytes(cache.saved()) + " saved before zstd, offer " + TrafficFormat.bytes(cache.uploaded()));
        });
        reply(source, "Keel: live custom payloads, uncompressed bytes by channel (tx / rx)");
        totals.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue()[0] + b.getValue()[1],
                a.getValue()[0] + a.getValue()[1])).limit(TOP_PACKETS).forEach(entry -> {
                    long[] counts = entry.getValue();
                    reply(source, entry.getKey() + "  " + TrafficFormat.bytes(counts[0]) + " / "
                            + TrafficFormat.bytes(counts[1]) + "  " + counts[2] + " packets");
                });
        return totals.size();
    }

    private static ServerMetrics metrics(CommandSourceStack source) {
        return ((TerrainSource) source.getServer().getConnection()).keel$metrics();
    }

    private static int packets(CommandSourceStack source, boolean sent) {
        Map<String, long[]> totals = metrics(source).packets();
        int countIndex = sent ? 0 : 2;
        int bytesIndex = countIndex + 1;
        long allBytes = 0;
        List<Map.Entry<String, long[]>> entries = new ArrayList<>();
        for (Map.Entry<String, long[]> entry : totals.entrySet()) {
            if (entry.getValue()[countIndex] > 0) {
                entries.add(entry);
                allBytes += entry.getValue()[bytesIndex];
            }
        }
        entries.sort((a, b) -> Long.compare(b.getValue()[bytesIndex], a.getValue()[bytesIndex]));
        reply(source, "Keel: uncompressed packets " + (sent ? "sent" : "received") + ", "
                + TrafficFormat.bytes(allBytes) + " since startup");
        for (Map.Entry<String, long[]> entry : entries.subList(0, Math.min(TOP_PACKETS, entries.size()))) {
            long[] value = entry.getValue();
            reply(source, String.format(Locale.ROOT, "%6s  %9s  %8d pkts  %s", TrafficFormat.percent(value[bytesIndex], allBytes),
                    TrafficFormat.bytes(value[bytesIndex]), value[countIndex], entry.getKey()));
        }
        return entries.size();
    }

    private static int traceStart(CommandSourceStack source) {
        ConnectionMetrics.TraceSettings settings = KeelMod.traceSettings();
        int count = metrics(source).setTrace(settings);
        reply(source, "Keel: recording " + count + " connection(s) and all new ones to "
                + settings.directory().toAbsolutePath());
        return count;
    }

    private static int traceStop(CommandSourceStack source) {
        int count = metrics(source).setTrace(null);
        reply(source, "Keel: trace recording stopped");
        return count;
    }

    private static int traceStatus(CommandSourceStack source) {
        ServerMetrics metrics = metrics(source);
        int recording = metrics.recordingCount();
        reply(source, "Keel: " + recording + " connection(s) recording, new connections "
                + (metrics.recordingNewConnections() ? "recorded" : "not recorded"));
        return recording;
    }

    /** Measured server-side connections, with the player name when known. */
    private static Map<ConnectionMetrics, String> connections(CommandSourceStack source) {
        Map<ConnectionMetrics, String> result = new LinkedHashMap<>();
        ServerConnectionListener listener = source.getServer().getConnection();
        if (listener == null) {
            return result;
        }
        //? if <1.18 {
        /*List<Connection> connections = ((TerrainSource) listener).keel$connections();
        *///?} else {
        List<Connection> connections = listener.getConnections();
        //?}
        synchronized (connections) {
            for (Connection connection : connections) {
                ConnectionMetrics metrics = ConnectionMetrics.of(((ConnectionAccessor) connection).keel$channel());
                if (metrics != null && metrics.isOpen()) {
                    result.put(metrics, name(connection));
                }
            }
        }
        return result;
    }

    private static String name(Connection connection) {
        PacketListener listener = connection.getPacketListener();
        //? if !configuration {
        /*if (listener instanceof ServerGamePacketListenerImpl game) return game.player.getGameProfile().getName();
        return String.valueOf(connection.getRemoteAddress());
        *///?} else {
        if (listener instanceof ServerCommonPacketListenerImpl) {
            //? if nameandid {
            /*return ((ServerCommonPacketListenerImpl) listener).getOwner().name();
            *///?} else {
            return ((ServerCommonPacketListenerImpl) listener).getOwner().getName();
            //?}
        }
        return connection.getLoggableAddress(true);
        //?}
    }

    private static void reply(CommandSourceStack source, String text) {
        //? if <1.19 {
        /*source.sendSuccess(new net.minecraft.network.chat.TextComponent(text), false);
        *///?} else if <1.20 {
        /*source.sendSuccess(Component.literal(text), false);
        *///?} else {
        source.sendSuccess(() -> Component.literal(text), false);
        //?}
    }
}
