package dev.ascherslink.legacy.hook;

import dev.ascherslink.legacy.config.AsConfig;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Auto reconnect on unexpected disconnect: retries after 2s/5s/10s up to 3 times, only while the
 * exact GuiDisconnected screen is still displayed. Manual cancel, Esc or non-retryable reasons abort.
 */
public final class AutoReconnect {
    private static final long[] BACKOFF_SECONDS = {2L, 5L, 10L};
    private static final String[] NON_RETRYABLE = {
            "banned", "ban:", "被封", "封禁", "ban from", "whitelist", "white-list", "白名单",
            "outdated", "版本不", "版本过", "incompatible", "protocol", "mismatch", "无法连接到此服务器版本",
            "server is full", "服务器已满", "maximum players", "authservers", "session is invalid", "令牌", "invalid session"
    };

    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "AschersLink-Reconnect");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicLong GENERATION = new AtomicLong();

    private static volatile boolean userCancelled;
    private static String activeKey = "";
    private static int stage;

    public static volatile String lastStatus = "未触发";

    private AutoReconnect() {}

    /** True only for the GuiConnecting construction initiated by one of our own retry timers. */
    private static volatile boolean autoAttempt;

    /**
     * A fresh manual connection attempt starts a new retry budget: any pending timer is invalidated
     * and the 2s/5s/10s stage sequence restarts. Without this, a player who had once auto-reconnected
     * to a server would hit "maximum retries" on the next, unrelated disconnect to the same address.
     * Our own retry attempts must keep the current stage, or the three-retry cap would never be hit.
     */
    public static synchronized void noteAttemptStarted() {
        userCancelled = false;
        if (!autoAttempt) {
            stage = 0;
            activeKey = "";
        }
        autoAttempt = false;
        GENERATION.incrementAndGet();
    }

    /** Called when the client actually enters the PLAY state: a successful (re)connect ends the episode. */
    public static synchronized void markJoinSuccess() {
        stage = 0;
        activeKey = "";
        autoAttempt = false;
        userCancelled = false;
        GENERATION.incrementAndGet();
    }

    /** Any manual cancel (Esc/back/button) aborts the pending timer and marks the episode cancelled. */
    public static synchronized void markUserCancel() {
        userCancelled = true;
        GENERATION.incrementAndGet();
        lastStatus = "已离开断线页或手动取消，停止重连";
    }

    public static void onDisconnected(Object gui) {
        try {
            if (!AsConfig.autoReconnect()) {
                lastStatus = "自动重连已关闭";
                return;
            }
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
            Object mc = mcClass.getMethod("func_71410_x").invoke(null);
            if (mc == null) return;

            Object reasonObj = field(gui, "field_146306_a").get(gui);
            Object msgObj = field(gui, "field_146304_f").get(gui);
            String reason = reasonObj instanceof String ? (String) reasonObj : "";
            String message = unformatted(msgObj);
            String combined = (reason + " " + message).toLowerCase(Locale.ROOT);

            if (userCancelled || combined.contains("aborted") || combined.contains("已中止")) {
                userCancelled = false;
                lastStatus = "手动取消连接，不重连";
                return;
            }
            for (String bad : NON_RETRYABLE) {
                if (combined.contains(bad)) {
                    lastStatus = "不可重试原因（封禁/白名单/版本/满员等），跳过重连";
                    return;
                }
            }

            String host = ConnectHooks.lastHost;
            int port = ConnectHooks.lastPort;
            if (host == null || port <= 0 || System.currentTimeMillis() - ConnectHooks.lastJoinMillis > 180_000L) {
                lastStatus = "无最近加入目标，跳过重连";
                return;
            }

            String key = host.toLowerCase(Locale.ROOT) + ":" + port;
            final int myStage;
            synchronized (AutoReconnect.class) {
                if (!key.equals(activeKey) || stage <= 0) {
                    activeKey = key;
                    stage = 0;
                }
                if (stage >= BACKOFF_SECONDS.length) {
                    lastStatus = "已达最大重试次数（3 次），停止重连";
                    stage = 0;
                    activeKey = "";
                    return;
                }
                myStage = stage;
                stage++;
            }
            final long delaySec = BACKOFF_SECONDS[myStage];
            final long gen = GENERATION.incrementAndGet();
            final Object capturedGui = gui;
            final Object capturedParent = field(gui, "field_146307_h").get(gui);
            final String capturedHost = host;
            final int capturedPort = port;
            final Object capturedServerData = ConnectHooks.lastServerData;

            lastStatus = (delaySec + " 秒后进行第 " + (myStage + 1) + " 次自动重连（Esc 或返回菜单取消）");
            TIMER.schedule(() -> attemptOnMain(mcClass, mc, capturedGui, capturedParent, capturedHost,
                    capturedPort, capturedServerData, gen, myStage), delaySec, TimeUnit.SECONDS);
        } catch (Throwable failure) {
            lastStatus = "重连检查异常: " + failure;
        }
    }

    private static void attemptOnMain(Class<?> mcClass, Object mc, Object capturedGui, Object parent,
                                      String host, int port, Object serverData, long gen, int myStage) {
        if (GENERATION.get() != gen || !AsConfig.autoReconnect()) return;
        try {
            mcClass.getMethod("func_152344_a", Runnable.class).invoke(mc, (Runnable) () -> {
                if (GENERATION.get() != gen) return;
                try {
                    Field screenField = mcClass.getField("field_71462_r");
                    if (screenField.get(mc) != capturedGui) {
                        lastStatus = "玩家已离开断线页，取消重连";
                        return;
                    }
                    lastStatus = "正在执行第 " + (myStage + 1) + " 次重连 " + host + ":" + port;
                    userCancelled = false;
                    Class<?> guiConnecting = Class.forName("net.minecraft.client.multiplayer.GuiConnecting");
                    Object next;
                    autoAttempt = true;
                    try {
                        if (serverData != null) {
                            Constructor<?> ctor = guiConnecting.getConstructor(Class.forName("net.minecraft.client.gui.GuiScreen"),
                                    mcClass, Class.forName("net.minecraft.client.multiplayer.ServerData"));
                            next = ctor.newInstance(parent, mc, serverData);
                        } else {
                            Constructor<?> ctor = guiConnecting.getConstructor(Class.forName("net.minecraft.client.gui.GuiScreen"),
                                    mcClass, String.class, int.class);
                            next = ctor.newInstance(parent, mc, host, port);
                        }
                    } finally {
                        // The hook fires synchronously inside the GuiConnecting constructor.
                        autoAttempt = false;
                    }
                    mcClass.getMethod("func_147108_a", Class.forName("net.minecraft.client.gui.GuiScreen")).invoke(mc, next);
                } catch (Throwable error) {
                    lastStatus = "重连启动失败: " + error;
                }
            });
        } catch (Throwable failure) {
            lastStatus = "主线程调度失败: " + failure;
        }
    }

    private static Field field(Object obj, String name) throws NoSuchFieldException {
        return dev.ascherslink.legacy.util.Reflects.field(obj, name);
    }

    private static String unformatted(Object chat) {
        if (chat == null) return "";
        try {
            Method m = chat.getClass().getMethod("func_150260_c");
            Object v = m.invoke(chat);
            return v instanceof String ? (String) v : chat.toString();
        } catch (Throwable ignored) {
            return chat.toString();
        }
    }
}
