package dev.ascherslink.legacy.hook;

import dev.ascherslink.legacy.util.Reflects;
import dev.keel.core.chunk.BatchFeedback;
import dev.keel.core.chunk.ChunkMotion;
import dev.keel.core.chunk.ChunkPriority;
import dev.keel.core.chunk.FlightDeferral;
import dev.keel.core.config.KeelConfig;
import dev.keel.core.nativeio.QuicStats;
import dev.keel.legacy.LegacyNetwork;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.KeelSession;
import dev.keel.netty.QuicChannel;
import io.netty.channel.Channel;

import java.lang.reflect.Field;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 1.7.10 equivalent of the modern PlayerChunkSender scheduler.
 *
 * <p>1.7.10 has no vanilla chunk-batch ACK packet, so upstream ChunkPacer / TcpChunkPacer /
 * BatchFeedback.acknowledged are not faked here. Transport feedback comes from
 * ConnectionMetrics.sampleTerrainPressure (QUIC queue + RTT) and Netty's outbound buffer;
 * BatchFeedback records local ready/selected queue delay only.</p>
 */
public final class ChunkSchedule {
    public static final class State {
        final ChunkMotion motion = new ChunkMotion();
        final BatchFeedback feedback = new BatchFeedback();
        final Map<Object, Long> pending = new IdentityHashMap<>();
        FlightDeferral flight;
        ChunkPriority priority;
        int tick;
        boolean flying;
        double x, z;
        double forwardX, forwardZ;
        int centerX, centerZ;
        long lastMs;
        long lastSampleNanos;
        long epochNanos;
        int lastLimit;
    }

    private static final Map<Object, State> STATES = new WeakHashMap<>();
    private static Field xField, yField, zField, yawField, groundField, capsField, flyField;

    private ChunkSchedule() {}

    public static State state(Object player) {
        synchronized (STATES) {
            State st = STATES.get(player);
            long now = System.currentTimeMillis();
            if (st == null || now - st.lastMs > 15_000L) {
                st = new State();
                STATES.put(player, st);
            }
            st.lastMs = now;
            return st;
        }
    }

    /** Called from PacingHook.limit (once per chunk in vanilla); throttled to one sample per tick. */
    public static State sample(Object player) {
        State st = state(player);
        long now = System.nanoTime();
        if (st.lastSampleNanos != 0 && now - st.lastSampleNanos < 35_000_000L) return st;
        if (st.lastSampleNanos == 0) st.epochNanos = now - 50_000_000L;
        st.lastSampleNanos = now;
        st.tick = (int) ((now - st.epochNanos) / 50_000_000L);
        recordSent(player, st, st.lastLimit);
        KeelConfig cfg = LegacyNetwork.settings();
        boolean active = cfg != null && cfg.prioritizeChunks();
        Channel channel = PacingHook.playerChannel(player);
        boolean keel = active && KeelSession.active(channel);

        double px = readDouble(player, "field_70165_t", xField, st.x);
        double py = readDouble(player, "field_70163_u", yField, 0);
        double pz = readDouble(player, "field_70161_v", zField, st.z);
        boolean onGround = readBoolean(player, "field_70128_L", groundField, true);
        st.flying = keel && cfg.flightDeferral() && !onGround && readFlying(player);
        st.motion.sample(st.tick, px, py, pz, st.flying);
        if (keel && st.motion.canDefer()) {
            if (st.flight == null) st.flight = new FlightDeferral();
        } else {
            st.flight = null;
        }
        st.x = px;
        st.z = pz;
        if (keel) {
            float yaw = readFloat(player, "field_70177_z", yawField, 0f);
            double rad = Math.toRadians(yaw);
            st.forwardX = -Math.sin(rad);
            st.forwardZ = Math.cos(rad);
            st.centerX = (int) Math.floor(px) >> 4;
            st.centerZ = (int) Math.floor(pz) >> 4;
            long rttMicros = 0;
            if (channel instanceof QuicChannel) {
                QuicStats stats = ((QuicChannel) channel).quicStats();
                if (stats != null) rttMicros = stats.rttMicros();
            }
            st.priority = st.motion.priority(st.centerX, st.centerZ, st.forwardX, st.forwardZ,
                    rttMicros, st.feedback.ackMicros(), st.pending.size());
        } else {
            st.priority = null;
        }
        return st;
    }

    /** Called from TrackingOrder.bulk once per vanilla pending-queue sort (every 4 ticks). */
    public static void bulk(Object player, List<?> queue) {
        State st = state(player);
        long now = System.nanoTime();
        Map<Object, Long> seen = new IdentityHashMap<>();
        for (Object pos : queue) {
            if (pos == null) continue;
            seen.put(pos, st.pending.getOrDefault(pos, now));
            if (!st.pending.containsKey(pos)) {
                long packed = pack(pos);
                st.feedback.ready(packed, now);
                if (st.flight != null) st.flight.ready(packed, st.tick);
            }
        }
        st.pending.clear();
        st.pending.putAll(seen);
        ChunkPriority priority = st.priority;
        if (priority == null) {
            // No per-tick sample yet (e.g. isolated callers): fall back to the static heading.
            try {
                double px = Reflects.field(player, "field_70165_t").getDouble(player);
                double pz = Reflects.field(player, "field_70161_v").getDouble(player);
                double rad = Math.toRadians(Reflects.field(player, "field_70177_z").getFloat(player));
                priority = new ChunkPriority((int) Math.floor(px) >> 4, (int) Math.floor(pz) >> 4,
                        -Math.sin(rad), Math.cos(rad));
            } catch (ReflectiveOperationException unavailable) {
                return;
            }
        }
        final ChunkPriority chosen = priority;
        if (queue.size() < 2) return;
        queue.sort(Comparator.comparingDouble(pos -> score(st, chosen, pos)));
    }

    private static double score(State st, ChunkPriority priority, Object pos) {
        try {
            int cx = Reflects.field(pos, "field_77276_a").getInt(pos);
            int cz = Reflects.field(pos, "field_77275_b").getInt(pos);
            double value = priority.score(cx, cz);
            if (st.flight != null && st.flight.recent(pack(pos), st.tick)) {
                double ahead = (cx - st.centerX) * st.forwardX + (cz - st.centerZ) * st.forwardZ;
                if (ahead < 0) value += 64.0;
            }
            return value;
        } catch (ReflectiveOperationException unavailable) {
            return Double.MAX_VALUE;
        }
    }

    /** Record the chunks chosen by the previous tick's quota as a local batch sample. */
    private static void recordSent(Object player, State st, int limit) {
        long now = System.nanoTime();
        int chosen = 0;
        try {
            List<?> queue = (List<?>) Reflects.field(player, "field_71129_f").get(player);
            if (queue != null && limit > 0) {
                for (Object pos : queue) {
                    if (chosen >= limit) break;
                    if (pos == null) continue;
                    st.feedback.selected(pack(pos), now);
                    st.pending.remove(pos);
                    chosen++;
                }
            }
        } catch (ReflectiveOperationException ignored) {
            return;
        }
        if (chosen > 0) st.feedback.sent(now);
    }

    /** Without batch ACKs, let the transport's own queue and RTT drive adaptive compression. */
    public static void pressure(Channel channel, KeelConfig cfg) {
        if (channel == null || cfg == null) return;
        ConnectionMetrics metrics = ConnectionMetrics.of(channel);
        if (metrics != null) metrics.sampleTerrainPressure(cfg);
    }

    private static long pack(Object pos) {
        try {
            int cx = Reflects.field(pos, "field_77276_a").getInt(pos);
            int cz = Reflects.field(pos, "field_77275_b").getInt(pos);
            return ((long) cx & 0xFFFFFFFFL) | (((long) cz & 0xFFFFFFFFL) << 32);
        } catch (ReflectiveOperationException unavailable) {
            return 0;
        }
    }

    private static double readDouble(Object target, String name, Field cached, double fallback) {
        try {
            Field f = cached != null ? cached : Reflects.field(target, name);
            assign(name, f);
            return f.getDouble(target);
        } catch (ReflectiveOperationException unavailable) {
            return fallback;
        }
    }

    private static boolean readBoolean(Object target, String name, Field cached, boolean fallback) {
        try {
            Field f = cached != null ? cached : Reflects.field(target, name);
            groundField = f;
            return f.getBoolean(target);
        } catch (ReflectiveOperationException unavailable) {
            return fallback;
        }
    }

    private static float readFloat(Object target, String name, Field cached, float fallback) {
        try {
            Field f = cached != null ? cached : Reflects.field(target, name);
            yawField = f;
            return f.getFloat(target);
        } catch (ReflectiveOperationException unavailable) {
            return fallback;
        }
    }

    private static boolean readFlying(Object player) {
        try {
            if (capsField == null) capsField = Reflects.field(player, "field_71075_bZ");
            Object caps = capsField.get(player);
            if (caps == null) return false;
            if (flyField == null) flyField = Reflects.field(caps, "field_75101_c");
            return flyField.getBoolean(caps);
        } catch (ReflectiveOperationException unavailable) {
            return false;
        }
    }

    private static void assign(String name, Field f) {
        if ("field_70165_t".equals(name)) xField = f;
        else if ("field_70163_u".equals(name)) yField = f;
        else if ("field_70161_v".equals(name)) zField = f;
    }
}
