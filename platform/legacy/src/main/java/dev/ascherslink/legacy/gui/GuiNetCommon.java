package dev.ascherslink.legacy.gui;

import dev.ascherslink.legacy.AschersLink;
import dev.ascherslink.legacy.config.AsConfig;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;

import java.util.List;

/** Common network settings page (2 checkboxes + read-only 6-line link status card). */
public class GuiNetCommon extends GuiScreen {
    private final GuiScreen parent;
    private boolean persistent;
    private boolean autoReconnect;

    public GuiNetCommon(GuiScreen parent) {
        this.parent = parent;
        this.persistent = AsConfig.persistentChunks();
        this.autoReconnect = AsConfig.autoReconnect();
    }

    @Override public void func_73866_w_() {
        this.field_146292_n.clear();
        int w = this.field_146294_l;
        int h = this.field_146295_m;
        int boxW = 304;
        int x = w / 2 - boxW / 2;
        this.field_146292_n.add(new GuiButton(10, x, 44, boxW, 20, persistentLabel()));
        this.field_146292_n.add(new GuiButton(11, x, 70, boxW, 20, reconnectLabel()));
        int bottomY = Math.min(h - 28, 232);
        this.field_146292_n.add(new GuiButton(12, x, bottomY, 198, 20, "高级网络设置…"));
        this.field_146292_n.add(new GuiButton(13, x + 206, bottomY, 98, 20, "完成"));
    }

    private String persistentLabel() { return "本机磁盘地形快照: " + (persistent ? "开" : "关"); }
    private String reconnectLabel() { return "意外掉线自动重连: " + (autoReconnect ? "开" : "关"); }

    @Override protected void func_146284_a(GuiButton button) {
        switch (button.field_146127_k) {
            case 10:
                persistent = !persistent;
                button.field_146126_j = persistentLabel();
                break;
            case 11:
                autoReconnect = !autoReconnect;
                button.field_146126_j = reconnectLabel();
                break;
            case 12:
                save();
                this.field_146297_k.func_147108_a(new GuiNetAdvanced(this));
                break;
            case 13:
                save();
                this.field_146297_k.func_147108_a(parent);
                break;
            default:
                break;
        }
    }

    private void save() {
        try {
            AsConfig.saveCommonSettings(persistent, autoReconnect);
        } catch (Throwable t) {
            System.err.println("[AschersLink] saveCommonSettings failed: " + t);
        }
    }

    @Override public void func_146281_b() {
        save();
        super.func_146281_b();
    }

    @Override protected void func_73869_a(char ch, int key) {
        if (key == 1) {
            save();
            this.field_146297_k.func_147108_a(parent);
        } else {
            super.func_73869_a(ch, key);
        }
    }

    @Override public void func_73863_a(int mouseX, int mouseY, float partial) {
        Gui.func_73734_a(0, 0, this.field_146294_l, this.field_146295_m, 0xC0101018);
        this.func_73732_a(this.field_146289_q, "网络与联机优化", this.field_146294_l / 2, 18, 0xFFFFFF);

        int boxW = 304;
        int x = this.field_146294_l / 2 - boxW / 2;
        int cardY = 102;
        Gui.func_73734_a(x, cardY - 4, x + boxW, cardY + 84, 0xA0181820);

        super.func_73863_a(mouseX, mouseY, partial);

        List<String> lines = AschersLink.statusLines();
        for (int i = 0; i < lines.size() && i < 6; i++) {
            String line = this.field_146289_q.func_78269_a(lines.get(i), boxW - 16);
            this.field_146289_q.func_78276_b(line, x + 8, cardY + i * 13, 0xE0E0E0);
        }
        this.func_73732_a(this.field_146289_q, "状态为只读信息；普通设置关闭页面时自动保存", this.field_146294_l / 2, Math.min(this.field_146295_m - 44, cardY + 90), 0x909090);
    }
}
