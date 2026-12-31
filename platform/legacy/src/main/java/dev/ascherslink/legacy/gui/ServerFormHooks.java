package dev.ascherslink.legacy.gui;

import dev.ascherslink.legacy.config.AsConfig;
import dev.ascherslink.legacy.hook.ServerHooks;
import dev.ascherslink.legacy.link.UdpTargets;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;

import java.util.Map;
import java.util.WeakHashMap;

/** Adds the optional "UDP 加速地址" input to GuiScreenAddServer and GuiScreenServerList. */
public final class ServerFormHooks {
    private static final Map<Object, FormState> FORMS = new WeakHashMap<>();

    private static final class FormState {
        GuiTextField udp;
        int udpLabelY;
    }

    private ServerFormHooks() {}

    public static void initForm(Object guiObj) {
        try {
            GuiScreen gui = (GuiScreen) guiObj;
            boolean addServer = gui.getClass().getSimpleName().equals("GuiScreenAddServer");
            int w = gui.field_146294_l;
            int h = gui.field_146295_m;
            Object sd = GuiAccess.readField(gui, addServer ? "field_146311_h" : "field_146301_f");
            if (sd == null) return;

            Object ipObj = sd.getClass().getField("field_78845_b").get(sd);
            String mainIp = ipObj instanceof String ? (String) ipObj : "";
            String[] mainParts = UdpTargets.splitMain(mainIp);
            String mainKey = UdpTargets.mainKey(mainParts[0], Integer.parseInt(mainParts[1]));

            String initial = ServerHooks.getUdpEndpoint(sd);
            if (initial == null || initial.isEmpty()) initial = AsConfig.getDirectUdp(mainKey);
            if (initial == null) initial = "";

            FormState st = new FormState();
            FontRenderer fr = GuiAccess.font();
            if (addServer) {
                GuiTextField name = (GuiTextField) GuiAccess.readField(gui, "field_146309_g");
                GuiTextField ip = (GuiTextField) GuiAccess.readField(gui, "field_146308_f");
                if (name != null) GuiAccess.setFieldPos(name, w / 2 - 100, 45);
                if (ip != null) GuiAccess.setFieldPos(ip, w / 2 - 100, 83);
                GuiButton rp = (GuiButton) GuiAccess.readField(gui, "field_152176_i");
                if (rp != null) rp.field_146129_i = 147;
                st.udp = new GuiTextField(fr, w / 2 - 100, 121, 200, 20);
                st.udpLabelY = 110;
                GuiButton done = GuiAccess.findButton(gui, 0);
                GuiButton cancel = GuiAccess.findButton(gui, 1);
                int doneY = Math.min(h - 56, Math.max(176, h / 4 + 100));
                if (done != null) done.field_146129_i = doneY;
                if (cancel != null) cancel.field_146129_i = Math.min(h - 32, doneY + 24);
            } else {
                GuiTextField ip = (GuiTextField) GuiAccess.readField(gui, "field_146302_g");
                if (ip != null) GuiAccess.setFieldPos(ip, w / 2 - 100, 114);
                st.udp = new GuiTextField(fr, w / 2 - 100, 148, 200, 20);
                st.udpLabelY = 137;
                GuiButton done = GuiAccess.findButton(gui, 0);
                GuiButton cancel = GuiAccess.findButton(gui, 1);
                int doneY = Math.min(h - 58, Math.max(176, h / 4 + 120));
                if (done != null) done.field_146129_i = doneY;
                if (cancel != null) cancel.field_146129_i = Math.min(h - 32, doneY + 24);
            }
            st.udp.func_146203_f(128);
            st.udp.func_146180_a(initial);
            FORMS.put(gui, st);
        } catch (Throwable t) {
            System.err.println("[AschersLink] initForm failed: " + t);
        }
    }

    public static void drawForm(Object guiObj) {
        try {
            GuiScreen gui = (GuiScreen) guiObj;
            FormState st = FORMS.get(gui);
            if (st == null) return;
            GuiAccess.font().func_78276_b("UDP 加速地址(选填，支持 :port / host:port / [IPv6]:port)", gui.field_146294_l / 2 - 100, st.udpLabelY, 0xA0A0A0);
            st.udp.func_146194_f();
        } catch (Throwable ignored) {
            // Drawing must never break vanilla screen.
        }
    }

    public static boolean keyFormPre(Object guiObj, int ch, int key) {
        try {
            FormState st = FORMS.get(guiObj);
            if (st == null || !st.udp.func_146206_l()) return false;
            if (key == 1 || key == 28 || key == 15) { // ESC / Enter / Tab: release focus, skip vanilla action.
                st.udp.func_146195_b(false);
                return true;
            }
            st.udp.func_146201_a((char) ch, key);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean mouseFormPre(Object guiObj, int x, int y, int button) {
        try {
            FormState st = FORMS.get(guiObj);
            if (st == null) return false;
            st.udp.func_146192_a(x, y, button);
            return st.udp.func_146206_l();
        } catch (Throwable t) {
            return false;
        }
    }

    public static void afterIpSet(Object guiObj) {
        try {
            FormState st = FORMS.get(guiObj);
            if (st == null) return;
            boolean addServer = guiObj.getClass().getSimpleName().equals("GuiScreenAddServer");
            Object sd = GuiAccess.readField(guiObj, addServer ? "field_146311_h" : "field_146301_f");
            if (sd == null) return;
            String text = st.udp.func_146179_b().trim();
            ServerHooks.setUdpEndpoint(sd, text.isEmpty() ? null : text);
            Object ipObj = sd.getClass().getField("field_78845_b").get(sd);
            String mainIp = ipObj instanceof String ? (String) ipObj : "";
            String[] parts = UdpTargets.splitMain(mainIp);
            String mainKey = UdpTargets.mainKey(parts[0], Integer.parseInt(parts[1]));
            AsConfig.setDirectUdp(mainKey, text);
        } catch (Throwable t) {
            System.err.println("[AschersLink] afterIpSet failed: " + t);
        }
    }
}
