package dev.keel.legacy;

import dev.keel.core.chunk.ChunkPriority;
import dev.keel.core.log.KeelLog;
import dev.keel.netty.KeelSession;
import dev.keel.netty.QuicChannel;
import io.netty.channel.Channel;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Sort only additions already selected by the game. Never retain a packet across ticks. */
public final class TrackingOrder {
    //? if fabric {
    /*private static final String HANDLER = "field_13987", MANAGER = "field_14127", CHANNEL = "field_11651";
    private static final String X = "field_9181", Z = "field_9180", YAW = "field_6031";
    *///?} else {
    private static final String HANDLER = "field_71135_a", MANAGER = "field_147371_a", CHANNEL = "field_150746_k";
    private static final String X = "field_77276_a", Z = "field_77275_b", YAW = "field_70177_z";
    //?}
    private static boolean warnedTracking;
    private static boolean warnedKeepAlive;
    private final ChunkPriority priority;
    private final List<Entry> additions = new ArrayList<>();
    private Method track;
    private Field x, z;

    private static final class Entry {
        final Object pos, packets;
        final double score;
        Entry(Object pos, Object packets, double score) {
            this.pos = pos;
            this.packets = packets;
            this.score = score;
        }
    }

    private TrackingOrder(Object player) throws ReflectiveOperationException {
        //? if launchwrapper {
        double px = (double) LegacyNetwork.field(player, "field_70165_t");
        double pz = (double) LegacyNetwork.field(player, "field_70161_v");
        //?} else if fabric {
        /*double px = (double) player.getClass().getMethod("method_23317").invoke(player);
        double pz = (double) player.getClass().getMethod("method_23321").invoke(player);
        *///?} else {
        /*double px = (double) player.getClass().getMethod("func_226277_ct_").invoke(player);
        double pz = (double) player.getClass().getMethod("func_226281_cx_").invoke(player);
        *///?}
        double yaw = Math.toRadians((float) LegacyNetwork.field(player, YAW));
        priority = new ChunkPriority((int) Math.floor(px) >> 4, (int) Math.floor(pz) >> 4, -Math.sin(yaw), Math.cos(yaw));
    }

    private static void warnTracking(Exception error) {
        if (!warnedTracking) KeelLog.warn("Leaving Minecraft chunk tracking order unchanged: " + error);
        warnedTracking = true;
    }

    private static Channel channel(Object handler) throws ReflectiveOperationException {
        Object manager = LegacyNetwork.field(handler, MANAGER);
        return manager == null ? null : (Channel) LegacyNetwork.field(manager, CHANNEL);
    }

    public static long deadline(long vanilla, Object handler) {
        try {
            //? if fabric {
            /*String pending = "field_14125";
            *///?} else {
            String pending = "field_194403_g";
            //?}
            if ((boolean) LegacyNetwork.field(handler, pending) && channel(handler) instanceof QuicChannel) {
                return Math.max(30000L, vanilla);
            }
        } catch (ReflectiveOperationException unavailable) {
            if (!warnedKeepAlive) KeelLog.warn("Keeping the vanilla keepalive deadline: " + unavailable);
            warnedKeepAlive = true;
        }
        return vanilla;
    }

    public static TrackingOrder begin(Object player) {
        if (LegacyNetwork.settings() == null || !LegacyNetwork.settings().prioritizeChunks()) return null;
        try {
            Object handler = LegacyNetwork.field(player, HANDLER);
            return handler != null && KeelSession.active(channel(handler)) ? new TrackingOrder(player) : null;
        } catch (ReflectiveOperationException error) {
            warnTracking(error);
            return null;
        }
    }

    private double score(Object pos) throws ReflectiveOperationException {
        if (x == null) {
            x = pos.getClass().getField(X);
            z = pos.getClass().getField(Z);
        }
        return priority.score(x.getInt(pos), z.getInt(pos));
    }

    /** 1.7.10: the per-player list is consumed in groups by the bulk chunk writer. */
    public static void bulk(Object player) {
        TrackingOrder order = begin(player);
        if (order == null) return;
        try {
            List<?> queue = (List<?>) LegacyNetwork.field(player, "field_71129_f");
            Map<Object, Double> scores = new IdentityHashMap<>();
            for (Object pos : queue) if (pos != null) scores.put(pos, order.score(pos));
            queue.sort(Comparator.comparingDouble(pos -> scores.getOrDefault(pos, Double.MAX_VALUE)));
        } catch (ReflectiveOperationException error) { warnTracking(error); }
    }

    /** 1.12: queues are shared. Preserve the vanilla score of every non-Keel watcher. */
    public static void shared(List<?> queue) {
        if (queue.size() < 2 || LegacyNetwork.settings() == null || !LegacyNetwork.settings().prioritizeChunks()) return;
        try {
            Map<Object, TrackingOrder> watchers = new IdentityHashMap<>();
            Map<Object, Double> scores = new IdentityHashMap<>();
            Method nearest = queue.get(0).getClass().getMethod("func_187270_g");
            for (Object entry : queue) {
                double best = (double) nearest.invoke(entry) / 256;
                Object pos = LegacyNetwork.field(entry, "field_187284_d");
                for (Object player : (List<?>) LegacyNetwork.field(entry, "field_187283_c")) {
                    if (!watchers.containsKey(player)) watchers.put(player, begin(player));
                    TrackingOrder order = watchers.get(player);
                    if (order != null) best = Math.min(best, order.score(pos));
                }
                scores.put(entry, best);
            }
            queue.sort(Comparator.comparingDouble(scores::get));
        } catch (ReflectiveOperationException error) { warnTracking(error); }
    }

    /** 1.16.5: intercept only this tracking call's newly visible positions. */
    public boolean add(Object owner, Object pos, Object packets) {
        try {
            if (track == null) {
                //? if fabric {
                /*String name = "method_17241";
                *///?} else {
                String name = "func_219199_a";
                //?}
                for (Class<?> c = owner.getClass(); c != null && track == null; c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) if (name.equals(m.getName()) && m.getParameterCount() == 5) {
                        track = m;
                        track.setAccessible(true);
                        break;
                    }
                }
                if (track == null) throw new NoSuchMethodException(name);
            }
            additions.add(new Entry(pos, packets, score(pos)));
            return true;
        } catch (ReflectiveOperationException error) {
            warnTracking(error);
            return false;
        }
    }

    public void flush(Object owner, Object player) {
        additions.sort(Comparator.comparingDouble(e -> e.score));
        try {
            for (Entry entry : additions) track.invoke(owner, player, entry.pos, entry.packets, false, true);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Could not finish chunk tracking", error);
        }
    }
}
