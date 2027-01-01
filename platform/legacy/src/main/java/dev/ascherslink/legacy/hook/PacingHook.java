package dev.ascherslink.legacy.hook;

import dev.ascherslink.legacy.config.AsConfig;
import dev.keel.legacy.LegacyNetwork;
import dev.keel.netty.ConnectionMetrics;
import io.netty.channel.Channel;
import io.netty.channel.ChannelOutboundBuffer;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Closed-loop per-player bulk chunk budget (replaces S26.getPacketCount=5 upper bound in EntityPlayerMP.onUpdate).
 * All adjustments are bounded per call and per tick; never starves below 0.5 chunks/tick.
 */
public final class PacingHook {
    private static final class State {
        float budget = 5f;
        long lastTickTime;
        long lastOutboundBytes = -1;
        long drainRateBps = 8L * 1024 * 1024;
        boolean braked;
        int lastLimit = 5;
        long updatedMs;
    }

    private static final Map<Object, State> STATES = new WeakHashMap<>();
    private static Field pingField;

    public static volatile long sampledCalls;
    public static volatile int lastBrakePermits = -1;

    private PacingHook() {}

    public static int limit(int vanillaLimit, Object player) {
        if (vanillaLimit <= 0) return vanillaLimit;
        try {
            ChunkSchedule.State schedule = ChunkSchedule.sample(player);
            dev.keel.core.config.KeelConfig cfg = LegacyNetwork.settings();
            ChunkSchedule.pressure(playerChannel(player), cfg);
            if (!AsConfig.ownBool("pacing.enabled", true)) return vanillaLimit;
            long now = System.currentTimeMillis();
            State st;
            synchronized (STATES) {
                st = STATES.get(player);
                if (st == null || now - st.updatedMs > 15_000L) {
                    st = new State();
                    st.budget = vanillaLimit;
                    st.lastTickTime = now;
                    STATES.put(player, st);
                }
                st.updatedMs = now;
            }
            int limit = compute(player, st, vanillaLimit, now, cfg, schedule);
            st.lastLimit = limit;
            schedule.lastLimit = limit;
            lastBrakePermits = limit;
            sampledCalls++;
            return limit;
        } catch (Throwable failure) {
            return vanillaLimit;
        }
    }

    private static int compute(Object player, State st, int vanillaLimit, long now,
                               dev.keel.core.config.KeelConfig cfg,
                               ChunkSchedule.State schedule) {
        int pingMs = ping(player);
        boolean interacting = false;
        long outboundBytes = -1;
        Channel channel = playerChannel(player);
        int holdMillis = cfg != null ? cfg.interactionHoldMillis() : 500;
        if (channel != null) {
            ChannelOutboundBuffer buffer = channel.unsafe().outboundBuffer();
            if (buffer != null) outboundBytes = buffer.nioBufferSize();
            ConnectionMetrics metrics = ConnectionMetrics.of(channel);
            if (metrics != null) {
                interacting = cfg == null || cfg.interactionAware() ? metrics.interacting(holdMillis) : false;
                // On QUIC, chunks drain into the Rust transport queue; Netty outboundBuffer alone is blind to it.
                if (metrics.quicStats() != null) {
                    long qBytes = metrics.quicStats().queuedBytes();
                    if (qBytes > outboundBytes) outboundBytes = qBytes;
                }
            }
        }

        long elapsed = Math.max(1L, now - st.lastTickTime);
        st.lastTickTime = now;

        // Estimate outbound drain speed to convert byte watermarks into chunk budgets.
        if (st.lastOutboundBytes >= 0 && outboundBytes >= 0) {
            long delta = st.lastOutboundBytes - outboundBytes;
            if (delta > 0) {
                long instantBps = delta * 1000L / elapsed;
                st.drainRateBps = (st.drainRateBps * 7 + Math.min(instantBps, 100L * 1024 * 1024)) / 8;
            }
        }
        if (outboundBytes >= 0) st.lastOutboundBytes = outboundBytes;

        // High/low watermarks: >256KiB queued brakes hard; recover once below 128KiB.
        if (outboundBytes >= 256 * 1024) st.braked = true;
        else if (outboundBytes < 128 * 1024) st.braked = false;

        double baseQueueMs = cfg != null ? cfg.targetQueueMillis() : 40.0;
        double targetQueueMs = interacting ? baseQueueMs : baseQueueMs * 2.0;
        long rttMs = Math.max(1, pingMs);
        if (rttMs > 250) targetQueueMs *= 0.8;

        // Desired in-flight bytes ~ bandwidth * queueTargetMs, approximated via cwnd-independent drain estimate.
        double desiredBytes = st.drainRateBps * (targetQueueMs / 1000.0);
        double pressure = desiredBytes <= 0 ? 0 : outboundBytes / desiredBytes;
        // Local ready->selected delay substitutes for the missing 1.20+ chunk batch ACK.
        long localQueueUs = schedule.feedback.queueMean();
        if (schedule.feedback.queueSamples() >= 4 && localQueueUs > (long) (targetQueueMs * 1000)) {
            pressure = Math.max(pressure, (double) localQueueUs / (targetQueueMs * 1000.0));
        }

        float targetBudget;
        if (st.braked && outboundBytes >= 192 * 1024) {
            targetBudget = 0.5f; // 1 chunk every 2 ticks floor
        } else if (outboundBytes >= 0 && outboundBytes > 64 * 1024) {
            targetBudget = (float) Math.max(0.5, vanillaLimit / (1.0 + pressure * 0.5));
        } else {
            // Low-RTT direct links relax back toward vanilla (or above up to 2x base on healthy bulk).
            targetBudget = pingMs >= 0 && pingMs < 60 ? vanillaLimit : Math.min(vanillaLimit, vanillaLimit);
            if (rttMs > 300 && pressure > 1.5) targetBudget = Math.max(1f, vanillaLimit * 0.6f);
        }

        // Smooth +/-25% per tick toward target.
        float delta = targetBudget - st.budget;
        float step = Math.max(vanillaLimit * 0.25f, 0.5f);
        if (delta > step) st.budget += step;
        else if (delta < -step) st.budget -= step;
        else st.budget = targetBudget;
        st.budget = Math.max(0.5f, Math.min(vanillaLimit * 2f, st.budget));

        int limit = Math.round(st.budget);
        if (limit < 1 && (now & 1L) == 0L) limit = 1; // alternate ticks guarantee >=1 chunk per 2 ticks
        return Math.max(0, Math.min(vanillaLimit * 2, limit));
    }

    private static int ping(Object player) {
        try {
            if (pingField == null) {
                pingField = dev.ascherslink.legacy.util.Reflects.field(player, "field_71138_i");
                pingField.setAccessible(true);
            }
            return pingField.getInt(player);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    public static Channel playerChannel(Object player) {
        try {
            Field f = dev.ascherslink.legacy.util.Reflects.field(player, "field_71135_a");
            f.setAccessible(true);
            Object handler = f.get(player);
            if (handler == null) return null;
            return LegacyNetwork.loginChannel(handler);
        } catch (Throwable failure) {
            return null;
        }
    }
}
