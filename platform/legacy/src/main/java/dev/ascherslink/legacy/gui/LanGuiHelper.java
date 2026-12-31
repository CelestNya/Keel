package dev.ascherslink.legacy.gui;

import dev.ascherslink.legacy.config.AsConfig;
import dev.ascherslink.legacy.hook.ServerHooks;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;

import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Callbacks invoked by ASM hooks on GuiShareToLan and GuiOptions. */
public final class LanGuiHelper {
    private static final Map<Object, ShareState> SHARE = new WeakHashMap<>();

    private static final class ShareState {
        GuiTextField port;
        GuiTextField maxPlayers;
        GuiTextField whitelist;
        boolean online;
        boolean wlEnabled;
        String error = "";
    }

    private LanGuiHelper() {}

    public static void initShare(Object guiObj) {
        try {
            GuiScreen gui = (GuiScreen) guiObj;
            ShareState s = new ShareState();
            s.online = AsConfig.lanOnlineMode();
            s.wlEnabled = AsConfig.lanWhitelistEnabled();
            int w = gui.field_146294_l;
            int h = gui.field_146295_m;
            FontRenderer fr = GuiAccess.font();

            s.port = new GuiTextField(fr, w / 2 - 155, 40, 150, 20);
            s.port.func_146203_f(5);
            s.port.func_146180_a(Integer.toString(AsConfig.lanPort()));

            s.maxPlayers = new GuiTextField(fr, w / 2 + 5, 40, 150, 20);
            s.maxPlayers.func_146203_f(3);
            s.maxPlayers.func_146180_a(Integer.toString(AsConfig.lanMaxPlayers()));

            s.whitelist = new GuiTextField(fr, w / 2 - 155, 104, 305, 20);
            s.whitelist.func_146203_f(512);
            s.whitelist.func_146180_a(AsConfig.lanWhitelistRaw());

            List<GuiButton> list = GuiAccess.buttons(gui);
            list.add(new GuiButton(203, w / 2 - 155, 68, 150, 20, onlineLabel(s.online)));
            list.add(new GuiButton(204, w / 2 + 5, 68, 150, 20, wlLabel(s.wlEnabled)));

            int modeY = Math.min(132, h - 80);
            GuiButton mode = GuiAccess.findButton(gui, 104);
            if (mode != null) mode.field_146129_i = modeY;
            GuiButton cheats = GuiAccess.findButton(gui, 103);
            if (cheats != null) cheats.field_146129_i = modeY;

            SHARE.put(gui, s);
        } catch (Throwable t) {
            System.err.println("[AschersLink] initShare failed: " + t);
        }
    }

    public static boolean shareActionPre(Object guiObj, Object btnObj) {
        try {
            GuiButton btn = (GuiButton) btnObj;
            ShareState s = SHARE.get(guiObj);
            if (s == null) return false;
            int id = btn.field_146127_k;
            if (id == 203) {
                s.online = !s.online;
                btn.field_146126_j = onlineLabel(s.online);
                return true;
            }
            if (id == 204) {
                s.wlEnabled = !s.wlEnabled;
                btn.field_146126_j = wlLabel(s.wlEnabled);
                return true;
            }
            if (id == 101) {
                String portRaw = s.port.func_146179_b().trim();
                String playersRaw = s.maxPlayers.func_146179_b().trim();
                boolean portOk = portRaw.matches("[0-9]+");
                boolean playersOk = playersRaw.matches("[0-9]+");
                try { if (portOk) AsConfig.parseIntStrict(portRaw, 1, 65535); else throw new NumberFormatException(); }
                catch (NumberFormatException e) { portOk = false; }
                try { if (playersOk) AsConfig.parseIntStrict(playersRaw, 1, 200); else throw new NumberFormatException(); }
                catch (NumberFormatException e) { playersOk = false; }

                s.port.func_146193_g(portOk ? 0xE0E0E0 : 0xFF5555);
                s.maxPlayers.func_146193_g(playersOk ? 0xE0E0E0 : 0xFF5555);
                if (!portOk || !playersOk) {
                    s.error = !portOk ? "端口须为 1–65535 的整数" : "最大人数须为 1–200 的整数";
                    return true; // Keep vanilla from opening LAN with invalid values.
                }
                AsConfig.saveLanValues(portRaw, playersRaw, s.online, s.wlEnabled, s.whitelist.func_146179_b());
                ServerHooks.refreshWhitelist();
                s.error = "";
                return false; // Proceed with vanilla start; ServerHooks.onShareToLan applies saved values.
            }
        } catch (Throwable t) {
            System.err.println("[AschersLink] shareActionPre failed: " + t);
        }
        return false;
    }

    public static void drawShare(Object guiObj, int mouseX, int mouseY) {
        try {
            GuiScreen gui = (GuiScreen) guiObj;
            ShareState s = SHARE.get(gui);
            if (s == null) return;
            FontRenderer fr = GuiAccess.font();
            int w = gui.field_146294_l;
            int h = gui.field_146295_m;
            int modeY = Math.min(132, h - 80);
            GuiButton mode = GuiAccess.findButton(gui, 104);
            if (mode != null) mode.field_146129_i = modeY;
            GuiButton cheats = GuiAccess.findButton(gui, 103);
            if (cheats != null) cheats.field_146129_i = modeY;

            fr.func_78276_b("端口", w / 2 - 155, 29, 0xA0A0A0);
            fr.func_78276_b("最大人数", w / 2 + 5, 29, 0xA0A0A0);
            fr.func_78276_b("按名字白名单（逗号/空格分隔，留空不限制）", w / 2 - 155, 93, 0xA0A0A0);
            if (s.whitelist.func_146179_b().isEmpty() && !s.whitelist.func_146206_l()) {
                fr.func_78276_b("例如: PlayerA, PlayerB", w / 2 - 151, 109, 0x707070);
            }
            s.port.func_146194_f();
            s.maxPlayers.func_146194_f();
            s.whitelist.func_146194_f();
            if (!s.error.isEmpty()) {
                fr.func_78276_b("§c" + s.error, w / 2 - fr.func_78256_a(s.error) / 2, 176, 0xFF5555);
            }
        } catch (Throwable t) {
            System.err.println("[AschersLink] drawShare failed: " + t);
        }
    }

    public static boolean keySharePre(Object guiObj, int ch, int key) {
        try {
            GuiTextField focused = focusedField(guiObj);
            if (focused == null) return false;
            if (key == 1 || key == 28) { // ESC / Enter -> unfocus only, never close or start.
                focused.func_146195_b(false);
                return true;
            }
            focused.func_146201_a((char) ch, key);
            filterNumeric(focused, focused == SHARE.get(guiObj).port ? 5 : 3);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean mouseSharePre(Object guiObj, int x, int y, int button) {
        try {
            ShareState s = SHARE.get(guiObj);
            if (s == null) return false;
            s.port.func_146192_a(x, y, button);
            s.maxPlayers.func_146192_a(x, y, button);
            s.whitelist.func_146192_a(x, y, button);
            unfocusOthers(s.port.func_146206_l() ? s.port
                    : s.maxPlayers.func_146206_l() ? s.maxPlayers
                    : s.whitelist.func_146206_l() ? s.whitelist : null, s);
            return focusedField(guiObj) != null; // Consume click only when a field is focused.
        } catch (Throwable t) {
            return false;
        }
    }

    public static void tickShare(Object guiObj) {
        ShareState s = SHARE.get(guiObj);
        if (s == null) return;
        s.port.func_146178_a();
        s.maxPlayers.func_146178_a();
        s.whitelist.func_146178_a();
    }

    private static void unfocusOthers(GuiTextField keep, ShareState s) {
        if (keep == null) return;
        if (s.port != keep) s.port.func_146195_b(false);
        if (s.maxPlayers != keep) s.maxPlayers.func_146195_b(false);
        if (s.whitelist != keep) s.whitelist.func_146195_b(false);
    }

    private static GuiTextField focusedField(Object guiObj) {
        ShareState s = SHARE.get(guiObj);
        if (s == null) return null;
        if (s.port.func_146206_l()) return s.port;
        if (s.maxPlayers.func_146206_l()) return s.maxPlayers;
        if (s.whitelist.func_146206_l()) return s.whitelist;
        return null;
    }

    private static void filterNumeric(GuiTextField field, int maxLen) {
        if (field != focusedPortOrPlayers(field)) return;
        String text = field.func_146179_b();
        String clean = text.replaceAll("[^0-9]", "");
        if (clean.length() > maxLen) clean = clean.substring(0, maxLen);
        if (!clean.equals(text)) field.func_146180_a(clean);
    }

    private static GuiTextField focusedPortOrPlayers(GuiTextField field) {
        for (ShareState s : SHARE.values()) {
            if (s.port == field || s.maxPlayers == field) return field;
        }
        return null;
    }

    private static String onlineLabel(boolean v) { return "正版验证: " + (v ? "开" : "关"); }
    private static String wlLabel(boolean v) { return "按名字白名单: " + (v ? "开" : "关"); }

    // ---- GuiOptions ----

    public static void initOptions(Object guiObj) {
        try {
            GuiScreen gui = (GuiScreen) guiObj;
            GuiButton done = GuiAccess.findButton(gui, 200);
            if (done == null) return;
            done.field_146128_h = gui.field_146294_l / 2 - 101;
            GuiAccess.setButtonWidth(done, 98);
            if (GuiAccess.findButton(gui, 321) == null) {
                GuiAccess.buttons(gui).add(new GuiButton(321, gui.field_146294_l / 2 + 3,
                        done.field_146129_i, 98, 20, "网络与联机优化…"));
            }
        } catch (Throwable t) {
            System.err.println("[AschersLink] initOptions failed: " + t);
        }
    }

    public static boolean optionsActionPre(Object guiObj, Object btnObj) {
        try {
            GuiButton btn = (GuiButton) btnObj;
            if (btn != null && btn.field_146127_k == 321) {
                GuiAccess.mc().func_147108_a(new GuiNetCommon((GuiScreen) guiObj));
                return true;
            }
        } catch (Throwable t) {
            System.err.println("[AschersLink] optionsActionPre failed: " + t);
        }
        return false;
    }
}
