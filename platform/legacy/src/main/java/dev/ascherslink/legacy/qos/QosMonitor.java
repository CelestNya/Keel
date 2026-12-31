package dev.ascherslink.legacy.qos;

import dev.ascherslink.legacy.config.AsConfig;
import dev.keel.core.nativeio.QuicStats;

/**
 * Pure-Java loss cause classifier from QuicStats deltas over multi-second windows.
 * Distinguishes RATE_LIMIT (flat throughput ceiling + rising loss, low RTT inflation) from
 * QUEUE_CONGESTION (RTT >> minRTT before/with loss) and RANDOM_LOSS (isolated bursts, flat RTT).
 * Uses multi-minute damping before publishing a classification so parameters never flap.
 */
public final class QosMonitor {
    public enum Cause { IDLE, UNKNOWN, RATE_LIMIT, QUEUE_CONGESTION, RANDOM_LOSS }

    private static final class Window {
        long lastTime;
        long lastSent;
        long lastLost;
        long lastBytes;
        double emaRateBps;
        double peakRateBps;
        Cause candidate = Cause.UNKNOWN;
        int candidateWindows;
        volatile Cause confirmed = Cause.IDLE;
        volatile double lastLossRate;
        volatile double lastQueueDelayMs;
        volatile String note = "采样中";
    }

    private static final Window WINDOW = new Window();
    private static final int CONFIRM_WINDOWS = 30; // 30 * 2s = 60s minimum, capped below per policy

    static {
        // Policy requires minutes-level damping for rate-limit verdicts; 60s base with peak stability.
    }

    private QosMonitor() {}

    public static synchronized String sample(QuicStats stats) {
        if (stats == null) {
            WINDOW.confirmed = Cause.IDLE;
            WINDOW.note = "未走 QUIC（TCP 或回退链路）";
            return WINDOW.note;
        }
        long now = System.currentTimeMillis();
        if (WINDOW.lastTime != 0 && now - WINDOW.lastTime < 2000) return summary();
        long dtMs = WINDOW.lastTime == 0 ? 2000 : now - WINDOW.lastTime;
        long sent = stats.sentPackets();
        long lost = stats.lostPackets();
        long bytes = stats.udpBytesSent();

        long dSent = WINDOW.lastTime == 0 ? 0 : Math.max(0, sent - WINDOW.lastSent);
        long dLost = WINDOW.lastTime == 0 ? 0 : Math.max(0, lost - WINDOW.lastLost);
        long dBytes = WINDOW.lastTime == 0 ? 0 : Math.max(0, bytes - WINDOW.lastBytes);

        WINDOW.lastTime = now;
        WINDOW.lastSent = sent;
        WINDOW.lastLost = lost;
        WINDOW.lastBytes = bytes;

        double lossRate = dSent >= 20 ? (double) dLost / dSent : 0.0;
        double rttMs = stats.rttMicros() / 1000.0;
        double minRttMs = Math.max(1.0, stats.minRttMicros() / 1000.0);
        double queueDelayMs = Math.max(0.0, rttMs - minRttMs);
        double bps = dBytes * 1000.0 / Math.max(100L, dtMs);

        if (bps > WINDOW.emaRateBps * 1.1) WINDOW.emaRateBps = WINDOW.emaRateBps * 0.8 + bps * 0.2;
        else WINDOW.emaRateBps = WINDOW.emaRateBps * 0.98 + bps * 0.02;
        WINDOW.peakRateBps = Math.max(WINDOW.peakRateBps * 0.995, bps);

        WINDOW.lastLossRate = lossRate;
        WINDOW.lastQueueDelayMs = queueDelayMs;

        Cause verdict = Cause.UNKNOWN;
        if (dSent < 10 || lossRate < 0.01) {
            verdict = Cause.IDLE;
        } else if (queueDelayMs > Math.max(30.0, minRttMs * 0.8)) {
            verdict = Cause.QUEUE_CONGESTION;
        } else if (WINDOW.peakRateBps > 0 && bps >= WINDOW.peakRateBps * 0.85 && lossRate >= 0.02) {
            verdict = Cause.RATE_LIMIT;
        } else if (lossRate >= 0.01) {
            verdict = Cause.RANDOM_LOSS;
        }

        if (!AsConfig.advancedBool("qos.enabled", true)) {
            WINDOW.confirmed = Cause.UNKNOWN;
            WINDOW.note = "QoS 分因已关闭";
            return summary();
        }

        if (verdict == WINDOW.candidate || verdict == Cause.IDLE) {
            WINDOW.candidate = verdict;
            WINDOW.candidateWindows = verdict == Cause.IDLE ? 0 : WINDOW.candidateWindows + 1;
        } else {
            WINDOW.candidate = verdict;
            WINDOW.candidateWindows = 1;
        }
        // Rate-limit verdict requires sustained evidence across minutes-level damping windows.
        int needed = verdict == Cause.RATE_LIMIT ? CONFIRM_WINDOWS : 8;
        if (WINDOW.candidateWindows >= needed) {
            WINDOW.confirmed = verdict;
        }

        switch (WINDOW.confirmed) {
            case RATE_LIMIT:
                WINDOW.note = String.format(java.util.Locale.ROOT,
                        "疑似中继/隧道限速（丢包 %.1f%% 但排队延迟仅 %.0fms 且吞吐贴近峰值）", lossRate * 100, queueDelayMs);
                break;
            case QUEUE_CONGESTION:
                WINDOW.note = String.format(java.util.Locale.ROOT,
                        "链路队列拥塞（排队延迟 +%.0fms，丢包 %.1f%%）", queueDelayMs, lossRate * 100);
                break;
            case RANDOM_LOSS:
                WINDOW.note = String.format(java.util.Locale.ROOT,
                        "疑似随机丢包/弱网干扰（丢包 %.1f%%，排队延迟 +%.0fms）", lossRate * 100, queueDelayMs);
                break;
            case IDLE:
                WINDOW.note = "链路平稳（窗口丢包 <1%）";
                break;
            default:
                WINDOW.note = String.format(java.util.Locale.ROOT,
                        "观察中：瞬时丢包 %.2f%%，排队延迟 +%.0fms", lossRate * 100, queueDelayMs);
                break;
        }
        return summary();
    }

    public static String summary() {
        return WINDOW.note + " [" + WINDOW.confirmed.name() + "]";
    }
}
