package dev.keel.mc.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.keel.core.config.ConfigOption;
import dev.keel.core.config.ConfigOption.Apply;
import dev.keel.core.config.ConfigOption.Group;
import dev.keel.core.config.ConfigOption.Kind;
import dev.keel.core.config.ConfigOption.Side;
import dev.keel.mc.config.ConfigMessage;
import dev.keel.mc.config.ConfigMessage.Action;
import dev.keel.mc.config.ConfigService;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** A screen owns a draft for exactly one destination. Server replies never edit local preferences. */
public final class ConfigScreen extends Screen {
    public static final KeyMapping OPEN = new KeyMapping("key.keel.config", InputConstants.KEY_J, KeyMapping.CATEGORY_MISC);
    private static final int INK = 0xff101921, PANEL = 0xff17242e, LINE = 0xff31424e;
    private static final int WHITE = 0xfff1f7f8, MUTED = 0xffa7bbc6, AQUA = 0xff6ae4d6;
    private static final int AMBER = 0xffffcc78, RED = 0xffff9185;
    private ConfigMessage remote;
    private ConfigMessage original;
    private Side scope;
    private Group group = Group.NETWORK;
    private final Map<ConfigOption, String> draft = new EnumMap<>(ConfigOption.class);
    private final List<ConfigOption> visible = new ArrayList<>();
    private Button save;
    private int left, top, right, bottom, split, fieldWidth, rowHeight, page, pages;
    private int waiting;
    private String notice = "";
    private boolean error;

    private ConfigScreen(ConfigMessage remote) {
        super(Component.translatable("keel.config.title"));
        this.remote = remote;
        select(remote == null ? localScope() : Side.SERVER);
    }

    private static Side localScope() {
        return Minecraft.getInstance().hasSingleplayerServer() ? Side.BOTH : Side.CLIENT;
    }

    public static void local() {
        Minecraft.getInstance().setScreen(new ConfigScreen(null));
    }

    public static void receive(Object listener, ConfigMessage message) {
        Minecraft game = Minecraft.getInstance();
        game.execute(() -> {
            if (game.getConnection() != listener) return;
            if (message.action() == Action.OPEN && (game.screen == null || game.screen instanceof ChatScreen)) {
                game.setScreen(new ConfigScreen(game.hasSingleplayerServer() ? null : message));
            } else if (game.screen instanceof ConfigScreen screen && screen.scope == Side.SERVER && screen.waiting > 0) {
                screen.result(message);
            } else if (message.action() == Action.FAILED && game.player != null) {
                game.player.displayClientMessage(Component.literal(text("failed")), false);
            }
        });
    }

    private static String text(String key, Object... args) {
        return I18n.get("keel.config." + key, args);
    }

    private static String id(Enum<?> value) { return value.name().toLowerCase(Locale.ROOT); }

    private void select(Side target) {
        scope = target;
        group = Group.NETWORK;
        page = 0;
        original = scope == Side.SERVER ? remote : ConfigService.snapshot(Action.OPEN, scope, true);
        draft.clear();
        draft.putAll(original.values());
        error = original.action() == Action.FAILED;
        notice = error ? text("failed") : "";
    }

    private Map<ConfigOption, String> changes() {
        var edits = new EnumMap<ConfigOption, String>(ConfigOption.class);
        draft.forEach((option, value) -> {
            if (!value.equals(original.values().get(option))) edits.put(option, value);
        });
        return edits;
    }

    private ConfigOption invalid() {
        for (var entry : changes().entrySet()) {
            try {
                entry.getKey().validate(entry.getValue());
            } catch (IllegalArgumentException e) {
                return entry.getKey();
            }
        }
        return null;
    }

    private void edit(ConfigOption option, String value) {
        draft.put(option, value);
        notice = "";
        error = false;
        updateSave();
    }

    private void updateSave() {
        save.active = waiting == 0 && !changes().isEmpty() && invalid() == null;
    }

    private void submit() {
        if (!save.active) return;
        var request = new ConfigMessage(Action.EDIT, original.revision(), changes(), Map.of());
        if (scope == Side.SERVER) {
            if (minecraft.getConnection() == null) return;
            waiting = 120;
            notice = text("saving");
            error = false;
            rebuildWidgets();
            minecraft.getConnection().send(new ServerboundCustomPayloadPacket(request));
        } else {
            result(ConfigService.save(request, scope, true, minecraft.getSingleplayerServer()));
        }
    }

    private void result(ConfigMessage response) {
        waiting = 0;
        error = response.action() != Action.SAVED;
        if (!error) {
            boolean reconnect = changes().keySet().stream().anyMatch(o -> apply(o) == Apply.CONNECT);
            original = response;
            if (scope == Side.SERVER) remote = response;
            draft.clear();
            draft.putAll(response.values());
            notice = text(!response.running().isEmpty() ? "pending" : reconnect ? "reconnect" : "saved");
        } else {
            notice = text(id(response.action()));
        }
        rebuildWidgets();
    }

    @Override public void tick() {
        if (waiting > 0 && --waiting == 0) {
            notice = text("timeout");
            error = true;
            rebuildWidgets();
        }
    }

    @Override public void onClose() {
        if (waiting > 0) return;
        if (changes().isEmpty()) super.onClose();
        else minecraft.setScreen(new ConfirmScreen(discard -> minecraft.setScreen(discard ? null : this),
                Component.literal(text("discard")), Component.literal(text("unsaved", changes().size()))));
    }

    @Override public boolean isPauseScreen() { return false; }

    private void switchTo(Side target) {
        if (scope == target || waiting > 0) return;
        if (!changes().isEmpty()) {
            notice = text("save_first");
            error = true;
            return;
        }
        select(target);
        rebuildWidgets();
    }

    @Override protected void init() {
        int w = Math.min(548, width - 12), h = Math.min(336, height - 12);
        left = (width - w) / 2;
        top = (height - h) / 2;
        right = left + w;
        bottom = top + h;
        split = left + Math.min(116, Math.max(82, w / 4));
        fieldWidth = Math.min(104, (right - split) / 3);
        int nav = top + 42;
        int step = Math.min(28, (h - 80) / 6);
        if (remote != null) {
            button(right - 146, top + 7, 68, 19, text("server"), scope == Side.SERVER, () -> switchTo(Side.SERVER));
            button(right - 76, top + 7, 68, 19, text("client"), scope == Side.CLIENT, () -> switchTo(Side.CLIENT));
        }
        for (Group category : Group.values()) {
            if (draft.keySet().stream().noneMatch(option -> option.group == category)) continue;
            button(left + 6, nav, split - left - 12, step - 2, text(id(category)), group == category, () -> {
                group = category;
                page = 0;
                rebuildWidgets();
            });
            nav += step;
        }
        var options = draft.keySet().stream().filter(o -> o.group == group).toList();
        int area = h - 102;
        int count = Math.max(1, area / 31);
        pages = Math.max(1, (options.size() + count - 1) / count);
        page = Math.min(page, pages - 1);
        rowHeight = Math.min(39, area / Math.max(1, Math.min(options.size(), count)));
        if (pages > 1) {
            button(right - 68, top + 37, 17, 16, "<", false, () -> turn(-1)).active = page > 0;
            button(right - 25, top + 37, 17, 16, ">", false, () -> turn(1)).active = page + 1 < pages;
        }
        visible.clear();
        visible.addAll(options.subList(page * count, Math.min(options.size(), (page + 1) * count)));
        for (int i = 0; i < visible.size(); i++) control(visible.get(i), top + 57 + i * rowHeight);

        button(left + 8, bottom - 27, 80, 20, text("reset"), false, () -> {
            for (ConfigOption option : options) edit(option, option.fallback);
            rebuildWidgets();
        });
        button(right - 150, bottom - 27, 58, 20, text("cancel"), false, this::onClose);
        save = button(right - 87, bottom - 27, 79, 20, text("save"), true, this::submit);
        updateSave();
    }

    private void turn(int amount) {
        int next = Math.clamp(page + amount, 0, pages - 1);
        if (page != next) {
            page = next;
            rebuildWidgets();
        }
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (vertical != 0 && x >= split && x <= right && y > top + 34 && y < bottom - 35) {
            turn(vertical < 0 ? 1 : -1);
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    private Button button(int x, int y, int w, int h, String label, boolean accent, Runnable click) {
        Button button = new Button(x, y, w, h, Component.literal(label), b -> click.run(), defaultText -> defaultText.get()) {
            @Override protected void renderWidget(GuiGraphics g, int mx, int my, float delta) {
                boolean hover = active && isHoveredOrFocused();
                int fill = !active ? 0xff202d37 : accent ? (hover ? 0xff26756e : 0xff15534f)
                        : (hover ? 0xff354b5b : 0xff243440);
                g.fill(getX(), getY(), getRight(), getBottom(), fill);
                if (accent && active) g.fill(getX(), getY(), getX() + 2, getBottom(), AQUA);
                if (hover) g.renderOutline(getX(), getY(), getWidth(), getHeight(), AQUA);
                g.drawCenteredString(font, getMessage(), getX() + getWidth() / 2, getY() + (getHeight() - 8) / 2,
                        !active ? 0xff778c99 : accent ? AQUA : WHITE);
            }
        };
        button.active = waiting == 0;
        return addRenderableWidget(button);
    }

    private String show(ConfigOption option, String value) {
        return switch (option.kind) {
            case FLAG -> text(Boolean.parseBoolean(value) ? "on" : "off");
            case CONTROLLER -> value.toUpperCase(Locale.ROOT);
            case LIST -> value.isEmpty() ? text("empty") : value;
            case INTEGER -> value;
        };
    }

    private Apply apply(ConfigOption option) {
        return scope == Side.CLIENT || option.side == Side.CLIENT ? Apply.CONNECT : option.serverApply;
    }

    private String bounds(ConfigOption option) {
        return option.kind == Kind.INTEGER ? "  ·  " + option.min + "–" + option.max : "";
    }

    private Component help(ConfigOption option) {
        var tip = Component.literal(text(option.key)).withStyle(ChatFormatting.AQUA)
                .append(Component.literal("\n" + text(option.key + ".help")).withStyle(ChatFormatting.WHITE))
                .append(Component.literal("\n" + text("default", show(option, option.fallback)) + bounds(option))
                        .withStyle(ChatFormatting.GRAY));
        if (original.running().containsKey(option)) {
            tip.append(Component.literal("\n" + text("current", show(option, original.running().get(option))))
                    .withStyle(ChatFormatting.GOLD));
        }
        return tip.append(Component.literal("\n" + option.key).withStyle(ChatFormatting.DARK_GRAY));
    }

    private void control(ConfigOption option, int y) {
        int w = option.kind == Kind.LIST ? right - split - 24 : fieldWidth;
        int x = right - 12 - w;
        int cy = y + (rowHeight - 20) / 2;
        String value = draft.get(option);
        if (option.kind == Kind.FLAG || option.kind == Kind.CONTROLLER) {
            Button toggle = button(x, cy, w, 20, show(option, value), "true".equals(value), () -> {
                String next = switch (value) {
                    case "true" -> "false";
                    case "false" -> "true";
                    case "bbr" -> "cubic";
                    case "cubic" -> "newreno";
                    default -> "bbr";
                };
                edit(option, next);
                rebuildWidgets();
            });
            toggle.setTooltip(Tooltip.create(help(option)));
            toggle.setTooltipDelay(Duration.ofMillis(400));
        } else {
            EditBox field = new EditBox(font, x, option.kind == Kind.LIST ? y + 34 : cy, w, 20,
                    Component.literal(text(option.key)));
            field.setMaxLength(option.kind == Kind.LIST ? option.max : 11);
            field.setValue(value);
            field.setEditable(waiting == 0);
            field.setResponder(raw -> edit(option, raw));
            field.setTooltip(Tooltip.create(help(option)));
            field.setTooltipDelay(Duration.ofMillis(600));
            addRenderableWidget(field);
        }
    }

    private void label(GuiGraphics g, String value, int x, int y, int space, int color) {
        String line = font.width(value) <= space ? value : font.plainSubstrByWidth(value, Math.max(0, space - 9)) + "...";
        g.drawString(font, line, x, y, color, false);
    }

    @Override public void renderBackground(GuiGraphics g, int mx, int my, float delta) {
        g.fill(0, 0, width, height, 0x99050b11);
        g.fill(left - 2, top - 2, right + 2, bottom + 2, 0x99060b0f);
        g.fill(left, top, right, bottom, INK);
        g.fill(split, top + 33, right, bottom - 34, PANEL);
        g.fill(left, top + 32, right, top + 33, LINE);
        g.fill(left, bottom - 35, right, bottom - 34, LINE);
        g.fill(left + 10, top + 10, left + 13, top + 23, AQUA);
        g.fill(left + 15, top + 13, left + 18, top + 23, AQUA);
        g.fill(left + 20, top + 8, left + 23, top + 23, AQUA);
        g.drawString(font, Component.literal("Keel").withStyle(ChatFormatting.BOLD), left + 30, top + 13, WHITE, false);
        label(g, text("title"), left + 62, top + 13, right - left - 214, MUTED);
        if (remote == null) g.drawString(font, text(id(scope)), right - 12 - font.width(text(id(scope))), top + 13, AQUA, false);
        g.drawString(font, text(id(group)), split + 12, top + 42, WHITE, false);
        if (pages > 1) g.drawCenteredString(font, (page + 1) + "/" + pages, right - 38, top + 41, MUTED);
        var edits = changes();
        var bad = invalid();
        for (int i = 0; i < visible.size(); i++) {
            ConfigOption option = visible.get(i);
            int y = top + 57 + i * rowHeight, x = split + 12;
            int space = right - x - 18 - (option.kind == Kind.LIST ? 0 : fieldWidth);
            boolean hover = mx >= split + 5 && mx < right - 5 && my >= y && my < y + rowHeight - 1;
            if (hover) g.fill(split + 5, y, right - 5, y + rowHeight - 1, 0xff1e303c);
            if (edits.containsKey(option)) g.fill(split + 5, y + 4, split + 7, y + rowHeight - 5, bad == option ? RED : AMBER);
            int base = y + (rowHeight - 21) / 2;
            label(g, text(option.key), x, base, space, bad == option ? RED : WHITE);
            Apply when = apply(option);
            String timing = text(original.running().containsKey(option) ? "pending" : id(when));
            int color = when == Apply.LIVE ? AQUA : when == Apply.RESTART ? AMBER : MUTED;
            label(g, timing + bounds(option), x, base + 12, space, color);
            if (hover && mx < x + space) setTooltipForNextRenderPass(help(option));
            if (option.kind == Kind.LIST) {
                g.drawWordWrap(font, Component.literal(text(option.key + ".help")), x, y + 62, space, MUTED);
            } else g.fill(x, y + rowHeight - 1, right - 12, y + rowHeight, LINE);
        }
        String status = bad != null ? text("bad", text(bad.key)) : !notice.isEmpty() ? notice :
                !edits.isEmpty() ? text("unsaved", edits.size()) :
                !original.running().isEmpty() ? text("pending") : text("hint");
        int available = right - left - 256;
        if (available < font.width(status)) {
            int start = split + 12 + font.width(text(id(group))) + 8;
            int space = right - start - (pages > 1 ? 74 : 10);
            if (!status.equals(text("hint"))) label(g, status, start, top + 42, space, bad != null || error ? RED : AMBER);
        } else label(g, status, left + 96, bottom - 21, available, bad != null || error ? RED : edits.isEmpty() ? MUTED : AMBER);
    }
}
