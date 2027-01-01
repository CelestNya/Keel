package dev.keel.legacy;

import dev.keel.core.log.KeelLog;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.TrafficMonitor;
import dev.keel.netty.ServerTraffic;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Render-thread only. Resolve the client classes lazily; dedicated servers never load them. */
public final class LegacyHud {
    private static LegacyHud instance;
    private static boolean failed;
    private static boolean requested;

    /** Chat closes its own screen after sending, so defer opening until the next frame. */
    public static boolean command(String message) {
        if (instance == null || !"/keel gui".equals(message.trim())) return false;
        requested = true;
        return true;
    }
    //? if cpwfml {
    /** Open the shared settings editor directly from the vanilla Options menu button. */
    public static boolean openConfig() {
        LegacyHud hud = instance;
        if (hud == null || failed) return false;
        try {
            if (hud.panel == null) hud.panel = new LegacyPanel(hud.options);
            Object host = hud.game.getClass().getMethod("func_71401_C").invoke(hud.game);
            new LegacyConfigScreen(hud.game, hud.font.get(hud.game), hud.panel, host).open();
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            KeelLog.error("Could not open Keel settings", error);
            return false;
        }
    }
    //?}
    private final Object game, options, combo;
    private final Field font;
    private final Method key, singleplayer;
    private final Field debug, hidden, screen;
    private final TrafficMonitor monitor = new TrafficMonitor(Boolean.getBoolean("keel.hud")
            ? TrafficMonitor.Mode.DETAILED : TrafficMonitor.Mode.OFF);
    private LegacyPanel panel;
    private boolean shown;
    private ServerTraffic.Snapshot server;
    private Method integrated, published, playerList;
    private boolean hostLookupFailed;

    private ServerTraffic.Snapshot hostTraffic() {
        if (hostLookupFailed) return null;
        try {
            if (integrated == null) {
                //? if fabric {
                /*integrated = game.getClass().getMethod("method_1576");
                published = integrated.getReturnType().getMethod("method_3860");
                playerList = integrated.getReturnType().getMethod("method_3760");
                *///?} else {
                integrated = game.getClass().getMethod("func_71401_C");
                published = integrated.getReturnType().getMethod("func_71344_c");
                //? if cpwfml {
                playerList = integrated.getReturnType().getMethod("func_71203_ab");
                //?} else {
                /*playerList = integrated.getReturnType().getMethod("func_184103_al");
                *///?}
                //?}
            }
            Object host = integrated.invoke(game);
            if (host == null || !(boolean) published.invoke(host)) return null;
            Object list = playerList.invoke(host);
            return list instanceof ServerTraffic.Source ? ((ServerTraffic.Source) list).keel$hostTraffic() : null;
        } catch (ReflectiveOperationException | RuntimeException error) {
            hostLookupFailed = true;
            KeelLog.error("Could not read integrated server traffic", error);
            return null;
        }
    }
    //? if cpwfml {
    private final Method f3Down, pressed, click;
    private boolean comboHeld;
    //?}

    public static void register(Object options) {
        if (failed || instance != null) return;
        try {
            instance = new LegacyHud(options);
        } catch (ReflectiveOperationException | RuntimeException error) {
            failed = true;
            KeelLog.error("Could not register Keel traffic controls", error);
        }
    }

    private LegacyHud(Object settings) throws ReflectiveOperationException {
        options = settings;
        //? if fabric {
        /*game = Class.forName("net.minecraft.class_310").getMethod("method_1551").invoke(null);
        font = game.getClass().getField("field_1772");
        debug = options.getClass().getField("field_1866");
        hidden = options.getClass().getField("field_1842");
        screen = game.getClass().getField("field_1755");
        singleplayer = game.getClass().getMethod("method_1542");
        Field bindings = options.getClass().getField("field_1839");
        Class<?> binding = Class.forName("net.minecraft.class_304");
        *///?} else {
        game = Class.forName("net.minecraft.client.Minecraft").getMethod("func_71410_x").invoke(null);
        font = game.getClass().getField("field_71466_p");
        debug = options.getClass().getField("field_74330_P");
        hidden = options.getClass().getField("field_74319_N");
        screen = game.getClass().getField("field_71462_r");
        singleplayer = game.getClass().getMethod("func_71387_A");
        Field bindings = options.getClass().getField("field_74324_K");
        Class<?> binding = Class.forName("net.minecraft.client.settings.KeyBinding");
        //?}
        //? if cpwfml {
        pressed = binding.getMethod("func_151470_d");
        click = binding.getMethod("func_151468_f");
        // LWJGL3ify rewrites game bytecode, but not reflective names. Its system-loader
        // compatibility shim has a different Display with no GLFW window.
        ClassLoader loader = game.getClass().getClassLoader();
        Method keyboard = null;
        try {
            Class<?> type;
            try {
                type = Class.forName("org.lwjglx.input.Keyboard", false, loader);
            } catch (ClassNotFoundException vanilla) {
                type = Class.forName("org.lwjgl.input.Keyboard", false, loader);
            }
            keyboard = type.getMethod("isKeyDown", int.class);
        } catch (ReflectiveOperationException | LinkageError error) {
            KeelLog.error("Keel F3 shortcut unavailable", error);
        }
        f3Down = keyboard;
        //?}
        //? if launchwrapper {
        boolean old = true;
        key = binding.getMethod("func_151463_i");
        //?} else if fabric {
        /*boolean old = false;
        key = binding.getMethod("method_1417", int.class, int.class);
        *///?} else {
        /*boolean old = false;
        key = binding.getMethod("func_197976_a", int.class, int.class);
        *///?}
        Object[] keys = (Object[]) bindings.get(settings);
        Object[] extended = (Object[]) Array.newInstance(binding, keys.length + 1);
        System.arraycopy(keys, 0, extended, 0, keys.length);
        combo = binding.getConstructor(String.class, int.class, String.class).newInstance("key.keel.traffic", old ? 37 : 75, "key.categories.misc");
        extended[keys.length] = combo;
        bindings.setAccessible(true);
        bindings.set(settings, extended);
    }

    /** Return true to let Minecraft consume the debug modifier on release. */
    public static boolean debugKey(boolean handled, int code, int scan, boolean repeat) {
        LegacyHud hud = instance;
        if (handled || hud == null || failed) return handled;
        try {
            if (hud.screen.get(hud.game) != null || hud.hidden.getBoolean(hud.options)) return false;
            //? if launchwrapper {
            if (code == 0 || code != (int) hud.key.invoke(hud.combo)) return false;
            //?} else {
            /*if (!(boolean) hud.key.invoke(hud.combo, code, scan)) return false;
            *///?}
            if (!repeat) hud.monitor.cycleMode();
            return true;
        } catch (ReflectiveOperationException error) {
            KeelLog.error("Could not read Keel debug binding", error);
            return false;
        }
    }

    public static void render(Object stack) {
        if (instance == null || failed) return;
        try {
            instance.update(stack, StreamTotals.client);
        } catch (ReflectiveOperationException | RuntimeException error) {
            failed = true;
            KeelLog.error("Could not draw Keel traffic overlay", error);
        }
    }

    private void update(Object stack, ConnectionMetrics m) throws ReflectiveOperationException {
        if (requested) {
            requested = false;
            if (screen.get(game) == null) {
                if (panel == null) panel = new LegacyPanel(options);
                //? if fabric {
                /*Object host = game.getClass().getMethod("method_1576").invoke(game);
                *///?} else {
                Object host = game.getClass().getMethod("func_71401_C").invoke(game);
                //?}
                new LegacyConfigScreen(game, font.get(game), panel, host).open();
            }
        }
        if (hidden.getBoolean(options)) {
            if (m != null) m.serverTraffic(false);
            return;
        }
        //? if cpwfml {
        // 1.7 toggles F3 on press and has no debug-key dispatcher.
        boolean comboClick = false;
        while ((boolean) click.invoke(combo)) comboClick = true;
        if (comboClick && !comboHeld && f3Down != null) {
            try {
                if ((boolean) f3Down.invoke(null, 61) && debugKey(false, (int) key.invoke(combo), 0, false)) {
                    debug.setBoolean(options, false);
                }
            } catch (ReflectiveOperationException | LinkageError error) {
                KeelLog.error("Could not read Keel F3 shortcut", error);
            }
        }
        comboHeld = (boolean) pressed.invoke(combo);
        //?}
        boolean debugOn = debug.getBoolean(options);
        long now = System.nanoTime() / 1000000;
        boolean local = m == null && (boolean) singleplayer.invoke(game);
        monitor.sample(m, local, now);
        boolean display = monitor.mode() != TrafficMonitor.Mode.OFF && !debugOn && screen.get(game) == null;
        ServerTraffic.Snapshot next = m != null ? m.serverTraffic(display && monitor.mode() == TrafficMonitor.Mode.DETAILED)
                : local && display ? hostTraffic() : null;
        if (server != next) {
            server = next;
            monitor.table().clear();
        }
        boolean notice = monitor.notice(now);
        if (!display && !notice) return;
        if (panel == null) panel = new LegacyPanel(options);
        if (display && monitor.table().size() == 0) {
            monitor.layout(panel, m, server);
            panel.measure(font.get(game), monitor.table());
        }
        panel.render(game, font.get(game), stack, display ? monitor.table() : null, notice, monitor.recovering());
        if (display && !shown && m != null) {
            shown = true;
            if (Boolean.getBoolean("keel.hud")) KeelLog.info("Keel traffic HUD rendered: " + m.transport());
        }
    }
}
