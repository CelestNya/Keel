package dev.ascherslink.legacy.gui;

import dev.ascherslink.legacy.config.AsConfig;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;

import java.util.Map;

/** Advanced page: client/server tabs with permission isolation, curated advanced.* diffs, 3s undo reset. */
public class GuiNetAdvanced extends GuiScreen {
    private final GuiScreen parent;
    private boolean serverSide;
    private boolean canEditServer;
    private GuiTextField viewDistanceBox;
    private Map<String, String> undoSnapshot;
    private boolean undoServerSide;
    private long undoUntilMillis;
    private String notice = "";

    private static final class Spec {
        final String key;
        final String label;
        final String tag;
        final boolean isBool;
        final String[] choices;
        final int min, max, step;
        final String fallback;

        Spec(String key, String label, String tag, int min, int max, int step, String fallback) {
            this.key = key; this.label = label; this.tag = tag; this.isBool = false;
            this.choices = null; this.min = min; this.max = max; this.step = step; this.fallback = fallback;
        }
        Spec(String key, String label, String tag, boolean boolType, String fallback) {
            this.key = key; this.label = label; this.tag = tag; this.isBool = true;
            this.choices = null; this.min = 0; this.max = 0; this.step = 0; this.fallback = fallback;
        }
        Spec(String key, String label, String tag, String[] choices, String fallback) {
            this.key = key; this.label = label; this.tag = tag; this.isBool = false;
            this.choices = choices; this.min = 0; this.max = 0; this.step = 0; this.fallback = fallback;
        }
    }

    private static final Spec[] CLIENT_SPECS = {
            new Spec("compression.level", "zstd 压缩等级(-7~19)", "[新连接]", -7, 19, 1, "3"),
            new Spec("compression.windowLog", "zstd 窗口对数(10~27)", "[新连接]", 10, 27, 1, "22"),
            new Spec("quic.congestion", "QUIC 拥塞控制", "[新连接]", new String[]{"bbr", "cubic", "newreno"}, "bbr"),
            new Spec("connect.quicTimeoutMillis", "QUIC 首连超时(ms)", "[新连接]", 100, 30000, 100, "4000"),
            new Spec("connect.tcpDelayMillis", "TCP 回退等待(ms)", "[新连接]", 0, 10000, 50, "1500"),
            new Spec("compression.adaptive", "自适应压缩开关", "[新连接]", true, "true"),
    };

    private static final Spec[] SERVER_SPECS = {
            new Spec("chunks.targetQueueMillis", "区块目标排队(ms)", "[即时]", 10, 200, 5, "40"),
            new Spec("chunks.interactionAware", "交互感知发块", "[即时]", true, "true"),
            new Spec("chunks.prioritize", "区块优先级调度", "[新连接]", true, "true"),
            new Spec("compression.level", "zstd 压缩等级", "[新连接]", -7, 19, 1, "3"),
            new Spec("fcc.level", "libdeflate 压缩等级(1~12)", "[即时]", 1, 12, 1, "6"),
    };

    public GuiNetAdvanced(GuiScreen parent) {
        this.parent = parent;
        this.serverSide = AsConfig.viewDistance() > 0 && hasLocalServer();
    }

    private static boolean hasLocalServer() {
        try {
            return net.minecraft.client.Minecraft.func_71410_x().func_71401_C() != null
                    || Class.forName("net.minecraft.server.MinecraftServer").getMethod("func_71276_C").invoke(null) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override public void func_73866_w_() {
        this.field_146292_n.clear();
        this.canEditServer = hasLocalServer();
        if (serverSide && !canEditServer) serverSide = false;

        int w = this.field_146294_l;
        int cx = w / 2;
        this.field_146292_n.add(new GuiButton(1, cx - 152, 26, 150, 20, "客户端参数差值"));
        this.field_146292_n.add(new GuiButton(2, cx + 2, 26, 150, 20, "服务端参数差值"));

        int listY = serverSide ? 80 : 56;
        if (serverSide) {
            viewDistanceBox = new GuiTextField(this.field_146289_q, cx - 152, 50, 64, 20);
            viewDistanceBox.func_146203_f(3);
            viewDistanceBox.func_146180_a(Integer.toString(AsConfig.viewDistance()));
            GuiButton apply = new GuiButton(3, cx - 80, 50, 154, 20, "应用视距(3-20)");
            apply.field_146124_l = canEditServer;
            this.field_146292_n.add(apply);
        } else {
            viewDistanceBox = null;
        }

        Spec[] specs = specs();
        for (int i = 0; i < specs.length; i++) {
            int y = listY + i * 24;
            boolean editable = !serverSide || canEditServer;
            GuiButton edit = new GuiButton(100 + i, cx - 4, y, 46, 20, "调整");
            edit.field_146124_l = editable;
            GuiButton clear = new GuiButton(200 + i, cx + 46, y, 32, 20, "清");
            clear.field_146124_l = editable;
            this.field_146292_n.add(edit);
            this.field_146292_n.add(clear);
        }

        int bottomY = Math.min(this.field_146295_m - 28, listY + specs.length * 24 + 4);
        boolean canUndo = undoSnapshot != null && System.currentTimeMillis() < undoUntilMillis
                && undoServerSide == serverSide;
        GuiButton reset = new GuiButton(30, cx - 152, bottomY, 92, 20, "重置差值");
        reset.field_146124_l = !serverSide || canEditServer;
        GuiButton undo = new GuiButton(31, cx - 56, bottomY, 72, 20, "撤销重置");
        undo.field_146124_l = canUndo;
        this.field_146292_n.add(reset);
        this.field_146292_n.add(undo);
        this.field_146292_n.add(new GuiButton(32, cx + 20, bottomY, 132, 20, "保存并返回"));
    }

    private Spec[] specs() { return serverSide ? SERVER_SPECS : CLIENT_SPECS; }

    @Override protected void func_146284_a(GuiButton button) {
        int id = button.field_146127_k;
        try {
            if (id == 1 || id == 2) {
                serverSide = id == 2;
                if (serverSide && !canEditServer) serverSide = false;
                undoSnapshot = null;
                notice = "";
                func_73866_w_();
                return;
            }
            if (id == 3 && viewDistanceBox != null) {
                String raw = viewDistanceBox.func_146179_b().trim();
                int vd = AsConfig.parseIntStrict(raw, 3, 20);
                AsConfig.setViewDistance(vd);
                notice = "视距已设为 " + vd + " [即时]";
                return;
            }
            if (id == 32) {
                this.field_146297_k.func_147108_a(parent);
                return;
            }
            if (id == 30) {
                undoSnapshot = AsConfig.resetAdvanced(serverSide);
                undoServerSide = serverSide;
                undoUntilMillis = System.currentTimeMillis() + 3000L;
                notice = "已清空本侧 advanced.* 差值，3 秒内可撤销";
                func_73866_w_();
                return;
            }
            if (id == 31) {
                if (undoSnapshot != null && System.currentTimeMillis() < undoUntilMillis) {
                    AsConfig.restoreAdvanced(undoServerSide, undoSnapshot);
                    notice = "已撤销重置";
                } else {
                    notice = "撤销窗口已过（3 秒）";
                }
                undoSnapshot = null;
                func_73866_w_();
                return;
            }
            Spec[] specs = specs();
            if (id >= 100 && id < 100 + specs.length) {
                cycleSpec(specs[id - 100]);
                func_73866_w_();
                return;
            }
            if (id >= 200 && id < 200 + specs.length) {
                AsConfig.setAdvanced(serverSide, specs[id - 200].key, null);
                notice = "已移除 " + specs[id - 200].key + " 差值";
                func_73866_w_();
            }
        } catch (NumberFormatException nfe) {
            notice = "请输入 3–20 的整数视距";
        } catch (Throwable t) {
            notice = "操作失败: " + t.getMessage();
        }
    }

    private void cycleSpec(Spec spec) throws Exception {
        String current = AsConfig.overrides(serverSide).get("advanced." + spec.key);
        String next;
        if (spec.isBool) {
            boolean base = current != null ? Boolean.parseBoolean(current)
                    : Boolean.parseBoolean(effectiveFor(spec.key));
            next = Boolean.toString(!base);
        } else if (spec.choices != null) {
            String eff = effectiveFor(spec.key);
            String base = current != null ? current : (eff.isEmpty() || "0".equals(eff) ? spec.fallback : eff);
            int idx = 0;
            for (int i = 0; i < spec.choices.length; i++) if (spec.choices[i].equalsIgnoreCase(base)) idx = i;
            next = spec.choices[(idx + 1) % spec.choices.length];
        } else {
            int base;
            try { base = Integer.parseInt(current != null ? current : effectiveFor(spec.key)); }
            catch (NumberFormatException e) { base = Integer.parseInt(spec.fallback); }
            base += spec.step;
            if (base > spec.max) base = spec.min;
            if (base < spec.min) base = spec.min;
            next = Integer.toString(base);
        }
        AsConfig.setAdvanced(serverSide, spec.key, next);
        notice = spec.key + " = " + next;
    }

    private static String effectiveFor(String key) {
        if (key.equals("fcc.level")) return Integer.toString(AsConfig.fccLevel());
        String v = AsConfig.getEffectiveKeel(key);
        return v.isEmpty() ? "0" : v;
    }

    private String valueText(Spec spec) {
        String diff = AsConfig.overrides(serverSide).get("advanced." + spec.key);
        if (diff != null) return diff + "*";
        return effectiveFor(spec.key);
    }

    @Override protected void func_73869_a(char ch, int key) {
        if (viewDistanceBox != null && viewDistanceBox.func_146206_l()) {
            if (key == 1 || key == 28) { viewDistanceBox.func_146195_b(false); return; }
            viewDistanceBox.func_146201_a(ch, key);
            String t = viewDistanceBox.func_146179_b().replaceAll("[^0-9]", "");
            if (t.length() > 2) t = t.substring(0, 2);
            viewDistanceBox.func_146180_a(t);
            return;
        }
        if (key == 1) this.field_146297_k.func_147108_a(parent);
        else super.func_73869_a(ch, key);
    }

    @Override protected void func_73864_a(int x, int y, int btn) {
        if (viewDistanceBox != null) viewDistanceBox.func_146192_a(x, y, btn);
        super.func_73864_a(x, y, btn);
    }

    @Override public void func_73876_c() {
        if (viewDistanceBox != null) viewDistanceBox.func_146178_a();
        if (undoSnapshot != null && System.currentTimeMillis() >= undoUntilMillis) {
            GuiButton b = GuiAccess.findButton(this, 31);
            if (b != null && b.field_146124_l) b.field_146124_l = false;
        }
    }

    @Override public void func_73863_a(int mouseX, int mouseY, float partial) {
        Gui.func_73734_a(0, 0, this.field_146294_l, this.field_146295_m, 0xC0101018);
        this.func_73732_a(this.field_146289_q, "高级网络设置", this.field_146294_l / 2, 8, 0xFFFFFF);

        int cx = this.field_146294_l / 2;
        int listY = serverSide ? 80 : 56;
        if (serverSide) {
            this.field_146289_q.func_78276_b("服务端视距", cx + 78, 56, 0xB0B0B0);
            this.field_146289_q.func_78276_b("[即时]", cx + 118, 56, 0x80FF80);
            if (viewDistanceBox != null) viewDistanceBox.func_146194_f();
        }

        Spec[] specs = specs();
        for (int i = 0; i < specs.length; i++) {
            int y = listY + i * 24;
            Spec s = specs[i];
            String line = this.field_146289_q.func_78269_a(s.label + " = " + valueText(s), 162);
            this.field_146289_q.func_78276_b(line, cx - 170, y + 6, 0xE0E0E0);
            this.field_146289_q.func_78276_b(s.tag, cx + 86, y + 6, 0x80C8FF);
        }

        super.func_73863_a(mouseX, mouseY, partial);

        int hintY = Math.min(this.field_146295_m - 44, listY + specs.length * 24 + 28);
        String status = notice.isEmpty()
                ? (serverSide && !canEditServer ? "非房主：服务端参数只读" : "* 表示自定义差值；未标 * 为当前默认值")
                : notice;
        this.func_73732_a(this.field_146289_q, this.field_146289_q.func_78269_a(status, 304), cx, hintY, 0xA8E0A8);
    }
}
