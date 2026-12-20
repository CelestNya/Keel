package dev.nettest.mc.command;

import com.mojang.brigadier.CommandDispatcher;
import dev.nettest.core.nativeio.QuicStats;
import dev.nettest.mc.NetTestMod;
import dev.nettest.mc.mixin.ConnectionAccessor;
import dev.nettest.netty.ConnectionMetrics;
import dev.nettest.netty.TrafficFormat;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConnectionListener;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code /nettest stats | packets [sent|received] | trace start|stop|status}.
 *
 * <p>Reports server-side measurements of every remote connection.
 */
public final class NetTestCommand {
    private static final int TOP_PACKETS = 12;

    private NetTestCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("nettest")
                .requires(source -> source.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("stats").executes(ctx -> stats(ctx.getSource())))
                .then(Commands.literal("packets")
                        .executes(ctx -> packets(ctx.getSource(), true))
                        .then(Commands.literal("sent").executes(ctx -> packets(ctx.getSource(), true)))
                        .then(Commands.literal("received").executes(ctx -> packets(ctx.getSource(), false))))
                .then(Commands.literal("trace")
                        .requires(source -> source.hasPermission(Commands.LEVEL_OWNERS))
                        .then(Commands.literal("start").executes(ctx -> traceStart(ctx.getSource())))
                        .then(Commands.literal("stop").executes(ctx -> traceStop(ctx.getSource())))
                        .then(Commands.literal("status").executes(ctx -> traceStatus(ctx.getSource())))));
    }

    private static int stats(CommandSourceStack source) {
        Map<ConnectionMetrics, String> connections = connections(source);
        reply(source, "NetTest: " + connections.size() + " remote connection(s)");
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
            if (metrics.tracing()) {
                line.append(" | REC");
            }
            reply(source, line.toString());
        });
        return connections.size();
    }

    private static int packets(CommandSourceStack source, boolean sent) {
        Map<String, long[]> totals = ConnectionMetrics.aggregateWithClosed(connections(source).keySet(), true);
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
        reply(source, "NetTest: uncompressed packets " + (sent ? "sent" : "received") + ", "
                + TrafficFormat.bytes(allBytes) + " since startup");
        for (Map.Entry<String, long[]> entry : entries.subList(0, Math.min(TOP_PACKETS, entries.size()))) {
            long[] value = entry.getValue();
            reply(source, String.format(Locale.ROOT, "%6s  %9s  %8d pkts  %s", TrafficFormat.percent(value[bytesIndex], allBytes),
                    TrafficFormat.bytes(value[bytesIndex]), value[countIndex], entry.getKey()));
        }
        return entries.size();
    }

    private static int traceStart(CommandSourceStack source) {
        ConnectionMetrics.TraceSettings settings = NetTestMod.traceSettings();
        ConnectionMetrics.setAutoTrace(settings);
        Map<ConnectionMetrics, String> connections = connections(source);
        connections.keySet().forEach(metrics -> metrics.startTrace(settings));
        reply(source, "NetTest: recording " + connections.size() + " connection(s) and all new ones to "
                + settings.directory().toAbsolutePath());
        return connections.size();
    }

    private static int traceStop(CommandSourceStack source) {
        ConnectionMetrics.setAutoTrace(null);
        Map<ConnectionMetrics, String> connections = connections(source);
        connections.keySet().forEach(ConnectionMetrics::stopTrace);
        reply(source, "NetTest: trace recording stopped");
        return connections.size();
    }

    private static int traceStatus(CommandSourceStack source) {
        long recording = connections(source).keySet().stream().filter(ConnectionMetrics::tracing).count();
        reply(source, "NetTest: " + recording + " connection(s) recording, new connections "
                + (ConnectionMetrics.autoTrace() == null ? "not recorded" : "recorded"));
        return (int) recording;
    }

    /** Measured server-side connections, with the player name when known. */
    private static Map<ConnectionMetrics, String> connections(CommandSourceStack source) {
        Map<ConnectionMetrics, String> result = new LinkedHashMap<>();
        ServerConnectionListener listener = source.getServer().getConnection();
        if (listener == null) {
            return result;
        }
        List<Connection> connections = listener.getConnections();
        synchronized (connections) {
            for (Connection connection : connections) {
                ConnectionMetrics metrics = ConnectionMetrics.of(((ConnectionAccessor) connection).nettest$channel());
                if (metrics != null && metrics.isOpen()) {
                    result.put(metrics, name(connection));
                }
            }
        }
        return result;
    }

    private static String name(Connection connection) {
        PacketListener listener = connection.getPacketListener();
        if (listener instanceof ServerCommonPacketListenerImpl) {
            return ((ServerCommonPacketListenerImpl) listener).getOwner().getName();
        }
        return connection.getLoggableAddress(true);
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
