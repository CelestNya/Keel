package dev.keel.legacy;

import dev.keel.core.log.KeelLog;
import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.KeelSession;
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
    /*private static final String CHANNEL = "field_11651", PROFILE = "method_7334";
    private static final String OPS = "method_14603", ENTRY = "method_14640";
    *///?} else {
    private static final String CHANNEL = "field_150746_k", PROFILE = "func_146103_bH";
    private static final String OPS = "func_152603_m", ENTRY = "func_152683_b";
    //?}

    private final ServerTraffic totals = new ServerTraffic();
    private final Map<Channel, Object> viewers = new IdentityHashMap<>();
    private volatile ServerTraffic.Snapshot latest;
    private Method ops, entry;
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
            if (KeelSession.supports(channel, NativeSession.CAPABILITY_SERVER_TRAFFIC)) {
                // Read the authenticated profile from the server's player, never the login packet.
                Object profile = player.getClass().getMethod(PROFILE).invoke(player);
                if (profile != null) viewers.put(channel, profile);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            warn(error);
        }
    }

    private boolean operator(Object list, Object profile) {
        try {
            // A LAN host can enable commands for everyone. Only an actual OP entry
            // grants remote access to traffic totals. Look it up again on every sample.
            if (entry == null) {
                ops = list.getClass().getMethod(OPS);
                entry = ops.getReturnType().getMethod(ENTRY, Object.class);
            }
            return entry.invoke(ops.invoke(list), profile) != null;
        } catch (ReflectiveOperationException | RuntimeException error) {
            warn(error);
            return false;
        }
    }

    private void warn(Exception error) {
        if (!warned) KeelLog.warn("Could not resolve server traffic access: " + error);
        warned = true;
    }

    public void tick(Object list) {
        long now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
        if (next != 0 && now < next) return;
        next = now + 1000;
        ServerTraffic.Snapshot sample = totals.sample(now);
        latest = sample;
        for (Iterator<Map.Entry<Channel, Object>> it = viewers.entrySet().iterator(); it.hasNext();) {
            Map.Entry<Channel, Object> viewer = it.next();
            Channel channel = viewer.getKey();
            if (!channel.isOpen()) it.remove();
            else TrafficFeed.publish(channel, operator(list, viewer.getValue()), sample);
        }
    }
}
