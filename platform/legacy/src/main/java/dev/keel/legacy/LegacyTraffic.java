package dev.keel.legacy;

import dev.keel.core.log.KeelLog;
import dev.keel.core.config.ConfigMessage;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.ServerTraffic;
import dev.keel.netty.TrafficFeed;
import io.netty.channel.Channel;

import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** One instance per player list. Only the immutable snapshot crosses to the host renderer. */
public final class LegacyTraffic {
    //? if fabric {
    /*private static final String SERVER = "method_14561", DEDICATED = "method_3816", LEVEL = "method_14623";
    private static final String CHANNEL = "field_11651", PROFILE = "method_7334";
    private static final String OPS = "method_14603", ENTRY = "method_14640";
    *///?} else {
    private static final String SERVER = "func_72365_p", DEDICATED = "func_71262_S", LEVEL = "func_152644_a";
    private static final String CHANNEL = "field_150746_k", PROFILE = "func_146103_bH";
    private static final String OPS = "func_152603_m", ENTRY = "func_152683_b";
    //?}

    private final ServerTraffic totals = new ServerTraffic();
    private final Map<Channel, Object> viewers = new IdentityHashMap<>();
    private volatile ServerTraffic.Snapshot latest;
    private Method ops, entry, getServer, dedicated, level;
    private boolean warned;
    private long next;

    public ServerTraffic.Snapshot snapshot() {
        return latest;
    }

    public void joined(Object manager, Object player) {
        try {
            Channel channel = (Channel) LegacyNetwork.field(manager, CHANNEL);
            ConnectionMetrics metrics = ConnectionMetrics.of(channel);
            if (metrics == null || !metrics.server()) return;
            totals.joined(metrics);
            // Config editing also works on a vanilla TCP connection.
            Object profile = player.getClass().getMethod(PROFILE).invoke(player);
            if (profile != null) viewers.put(channel, profile);
        } catch (ReflectiveOperationException | RuntimeException error) {
            warn(error);
        }
    }

    private Object operator(Object list, Object profile) {
        try {
            // A LAN host can enable commands for everyone. Only an actual OP entry
            // grants remote access to traffic totals. Look it up again on every sample.
            if (entry == null) {
                ops = list.getClass().getMethod(OPS);
                entry = ops.getReturnType().getMethod(ENTRY, Object.class);
            }
            return entry.invoke(ops.invoke(list), profile);
        } catch (ReflectiveOperationException | RuntimeException error) {
            warn(error);
            return null;
        }
    }

    private void request(Object list, Channel channel, Object profile, ConfigMessage message) {
        if (message.action != ConfigMessage.Action.OPEN && message.action != ConfigMessage.Action.EDIT) return;
        try {
            if (getServer == null) getServer = list.getClass().getMethod(SERVER);
            Object server = getServer.invoke(list);
            if (dedicated == null) dedicated = Class.forName("net.minecraft.server.MinecraftServer").getMethod(DEDICATED);
            Object op = (boolean) dedicated.invoke(server) ? operator(list, profile) : null;
            if (op != null && level == null) level = op.getClass().getMethod(LEVEL);
            int access = op == null ? 0 : (int) level.invoke(op);
            dev.keel.core.config.ConfigService service = LegacyNetwork.service(server);
            LegacyConfigChannel.send(channel, true, message.action == ConfigMessage.Action.OPEN
                    ? service.open(access) : service.receive(message, access));
        } catch (ReflectiveOperationException | RuntimeException error) {
            warn(error);
            LegacyConfigChannel.send(channel, true, ConfigMessage.empty(ConfigMessage.Action.FAILED));
        }
    }

    private void warn(Exception error) {
        if (!warned) KeelLog.warn("Could not resolve server traffic access: " + error);
        warned = true;
    }

    public void tick(Object list) {
        long now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
        boolean sample = next == 0 || now >= next;
        if (sample) {
            next = now + 1000;
            latest = totals.sample(now);
        }
        for (Iterator<Map.Entry<Channel, Object>> it = viewers.entrySet().iterator(); it.hasNext();) {
            Map.Entry<Channel, Object> viewer = it.next();
            Channel channel = viewer.getKey();
            if (!channel.isOpen()) it.remove();
            else {
                LegacyPackets packets = StreamTotals.of(channel);
                ConfigMessage message = packets == null ? null : packets.config.poll();
                if (message != null) request(list, channel, viewer.getValue(), message);
                if (sample) TrafficFeed.publish(channel, operator(list, viewer.getValue()) != null, latest);
            }
        }
    }
}
