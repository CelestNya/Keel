package dev.ascherslink.legacy;

import dev.ascherslink.legacy.config.AsConfig;
import dev.ascherslink.legacy.fcc.LibDeflateDeflater;
import dev.ascherslink.legacy.hook.AutoReconnect;
import dev.ascherslink.legacy.hook.PacingHook;
import dev.ascherslink.legacy.hook.ServerHooks;
import dev.ascherslink.legacy.link.ConnectRegistry;
import dev.ascherslink.legacy.qos.QosMonitor;
import dev.keel.core.nativeio.QuicStats;
import dev.keel.legacy.LegacyNetwork;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.chunk.ChunkStats;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/** Main AschersLink entry point invoked from KeelMod after LegacyNetwork.initialize. */
public final class AschersLink {
    private static final Logger LOG = LogManager.getLogger("AschersLink");
    private static final CopyOnWriteArrayList<WeakReference<Channel>> CHANNELS = new CopyOnWriteArrayList<>();
    private static volatile boolean fccReady;

    private AschersLink() {}

    public static void init(Path gameDir) {
        com.aschers.fastchunkcodec.LibDeflateBridge.configureDirectory(gameDir.resolve(".ascherslink/natives"));
        AsConfig.initialize(gameDir);
        ServerHooks.refreshWhitelist();
        fccReady = LibDeflateDeflater.selfTest();
        LOG.info("[AschersLink] Initialized: libdeflateReady=" + fccReady + ", fccError="
                + (fccReady ? "none" : String.valueOf(com.aschers.fastchunkcodec.LibDeflateBridge.getLoadError())));
    }

    public static boolean isFccReady() { return fccReady; }

    /** Called from LegacyNetwork.finishRegistration via Keel's NetworkTransformer channelActive hook (client and server managers). */
    public static void onChannelActive(Object ctxObj) {
        try {
            if (!(ctxObj instanceof ChannelHandlerContext)) return;
            Channel ch = ((ChannelHandlerContext) ctxObj).channel();
            CHANNELS.add(new WeakReference<>(ch));
            ch.closeFuture().addListener((ChannelFutureListener) f -> pruneClosed(ch));
        } catch (Throwable ignored) {
            // Tracking is observational only.
        }
    }

    private static void pruneClosed(Channel ch) {
        CHANNELS.removeIf(ref -> ref.get() == null || ref.get() == ch);
    }

    public static Channel primaryClientChannel() {
        Channel best = null;
        for (WeakReference<Channel> ref : CHANNELS) {
            Channel ch = ref.get();
            if (ch == null || !ch.isOpen()) continue;
            ConnectionMetrics m = ConnectionMetrics.of(ch);
            if (m != null && !m.server()) return ch;
            best = ch;
        }
        return best;
    }

    public static List<String> statusLines() {
        List<String> lines = new ArrayList<>();
        Channel ch = primaryClientChannel();
        ConnectionMetrics m = ch != null ? ConnectionMetrics.of(ch) : null;
        String cacheFlag = AsConfig.persistentChunks() ? "开" : "关";

        if (ch == null || m == null || !ch.isActive()) {
            lines.add("链路通道：未连接服务器");
            lines.add("区块快照：磁盘快照 " + cacheFlag + "（连接后统计缓存命中）");
            lines.add("传输统计：进入服务器后显示 RTT / 丢包 / 窗口");
            lines.add(fccLine());
            lines.add("区块整形：pacing " + (AsConfig.advancedBool("pacing.enabled", true) ? "AUTO 闭环" : "关闭")
                    + " ｜ 链路记忆 " + ConnectRegistry.memoryCount() + " 条");
            lines.add("QoS 判定：未连接 ｜ 重连：" + AutoReconnect.lastStatus);
            return lines;
        }

        QuicStats qs = m.quicStats();
        String transport = m.transport();
        boolean quic = qs != null || (transport != null && transport.toLowerCase(Locale.ROOT).contains("quic"));
        lines.add("链路通道：" + (quic ? "QUIC" : "TCP") + (m.optimized() ? "（Keel 压缩/缓存已启用）" : "（未启用 Keel 优化）")
                + (ch.remoteAddress() != null ? " → " + safeAddr(ch.remoteAddress().toString()) : ""));

        ChunkStats cs = m.chunkStats();
        if (cs != null) {
            lines.add(String.format(Locale.ROOT, "区块缓存：引用 %d 次，落盘命中 %d，增量 %d，节省 %.1f KB（磁盘快照 %s）",
                    cs.hits(), cs.persistentHits(), cs.deltas(), cs.savedBytes() / 1024.0, cacheFlag));
        } else {
            long firstMs = m.firstChunkMillis();
            lines.add("区块统计：首包区块耗时 " + (firstMs >= 0 ? firstMs + " ms" : "记录中") + "（磁盘快照 " + cacheFlag + "）");
        }

        if (qs != null) {
            QosMonitor.sample(qs);
            lines.add(String.format(Locale.ROOT, "QUIC 状态：RTT %.1f ms（最低 %.1f ms），丢包 %.2f%%，MTU %d",
                    qs.rttMicros() / 1000.0, qs.minRttMicros() / 1000.0, qs.lossRate() * 100.0, qs.mtu()));
        } else {
            lines.add("TCP 链路：TCP_NODELAY 已启用，超时保护 120 秒");
        }

        lines.add(fccLine());
        String pacing = AsConfig.advancedBool("pacing.enabled", true)
                ? "AUTO 额度 " + PacingHook.lastBrakePermits : "已关闭";
        lines.add("自动整形：" + pacing + " ｜ 链路记忆 " + ConnectRegistry.memoryCount() + " 条");
        lines.add("QoS 判定：" + QosMonitor.summary());
        return lines;
    }

    private static String fccLine() {
        long total = LibDeflateDeflater.libdeflateCalls;
        double ratio = LibDeflateDeflater.inputBytes == 0 ? 0.0
                : 100.0 * LibDeflateDeflater.outputBytes / LibDeflateDeflater.inputBytes;
        if (!fccReady) return "区块预压缩：libdeflate 不可用，自动使用原版压缩";
        return String.format(Locale.ROOT, "区块预压缩：libdeflate level %d（%d 次，平均压缩后 %.1f%%）",
                AsConfig.fccLevel(), total, ratio);
    }

    private static String safeAddr(String s) {
        return s.startsWith("/") ? s.substring(1) : s;
    }

    public static String linkMemoryLine() {
        return "链路记忆：TCP 优先 10 分钟有效记录 " + ConnectRegistry.memoryCount() + " 条";
    }

    public static void reloadAll() {
        AsConfig.loadAll();
        AsConfig.applyKeel();
        ServerHooks.refreshWhitelist();
        LOG.info("[AschersLink] Configuration reloaded");
    }

    public static KeelStatusSnapshot snapshotKeel() {
        return new KeelStatusSnapshot(LegacyNetwork.settings().quicEnabled(), LegacyNetwork.settings().tcpEnabled());
    }

    public static final class KeelStatusSnapshot {
        public final boolean quic;
        public final boolean tcp;
        KeelStatusSnapshot(boolean quic, boolean tcp) { this.quic = quic; this.tcp = tcp; }
    }

    public static void setLayersBypass(Channel channel, boolean bypass) {
        ChunkCache.setLayersDisabled(channel, bypass);
    }
}
