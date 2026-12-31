package dev.ascherslink.legacy.hook;

import dev.ascherslink.legacy.link.ConnectRegistry;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Hooks for GuiConnecting to hand off optional per-connection UDP endpoint and track join targets. */
public final class ConnectHooks {
    public static volatile String lastHost;
    public static volatile int lastPort;
    public static volatile Object lastServerData;
    public static volatile Object lastParentScreen;
    public static volatile long lastJoinMillis;

    private static Field currentServerDataField;
    private static Field parentScreenField;
    private static Field serverIpField;
    private static Method getCurrentServerData;

    private ConnectHooks() {}

    public static void onGuiConnecting(Object gui, String host, int port) {
        try {
            AutoReconnect.noteAttemptStarted();
            lastHost = host;
            lastPort = port;
            lastJoinMillis = System.currentTimeMillis();

            Object serverData = currentServerData(gui);
            String sdIp = null;
            String sdUdp = null;
            if (serverData != null) {
                sdIp = readIp(serverData);
                sdUdp = ServerHooks.getUdpEndpoint(serverData);
                lastServerData = serverData;
            } else {
                lastServerData = null;
            }
            lastParentScreen = parentScreen(gui);
            ConnectRegistry.beginConnect(host, port, sdIp, sdUdp);
        } catch (Throwable failure) {
            System.err.println("[AschersLink] Connect route hook failed (vanilla join continues): " + failure);
        }
    }

    private static Object currentServerData(Object gui) {
        try {
            Object mc = gui.getClass().getField("field_146297_k").get(gui);
            if (mc == null) {
                Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
                mc = mcClass.getMethod("func_71410_x").invoke(null);
            }
            if (getCurrentServerData == null) {
                getCurrentServerData = mc.getClass().getMethod("func_147104_D");
            }
            return getCurrentServerData.invoke(mc);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object parentScreen(Object gui) {
        try {
            if (parentScreenField == null) {
                parentScreenField = dev.ascherslink.legacy.util.Reflects.field(gui, "field_146374_i");
                parentScreenField.setAccessible(true);
            }
            return parentScreenField.get(gui);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readIp(Object serverData) {
        try {
            if (serverIpField == null) serverIpField = serverData.getClass().getField("field_78845_b");
            Object v = serverIpField.get(serverData);
            return v instanceof String ? (String) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
