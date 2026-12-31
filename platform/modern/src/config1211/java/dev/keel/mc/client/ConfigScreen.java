package dev.keel.mc.client;

import dev.keel.core.config.ConfigOption;
import dev.keel.core.config.ConfigOption.Apply;
import dev.keel.core.config.ConfigOption.Kind;
import dev.keel.core.config.ConfigOption.Side;
import dev.keel.mc.config.ConfigMessage;
import dev.keel.mc.config.ConfigMessage.Action;
import dev.keel.mc.config.ConfigService;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.tabs.GridLayoutTab;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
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
    private static final int HEADER = 58;
    private static final int FOOTER = 48;
    private ConfigMessage remote;
    private ConfigMessage original;
    private Side scope;
    private final Map<ConfigOption, String> edits = new EnumMap<>(ConfigOption.class);
    private ConfigOption invalid;
    private String group = "all";
    private String query = "";
    private SettingsList rows;
    private TabNavigationBar tabs;
    private Button reset, close, save;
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
                if (game.hasSingleplayerServer() || message.values().isEmpty()) local();
                else game.setScreen(new ConfigScreen(message));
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
        group = "all";
        query = "";
        original = scope == Side.SERVER ? remote : ConfigService.snapshot(Action.OPEN, scope, true);
        error = original.action() == Action.FAILED;
        notice = error ? text("failed") : "";
    }

    private String value(ConfigOption option) {
        return edits.getOrDefault(option, original.values().get(option));
    }

    private void edit(ConfigOption option, String value) {
        if (value.equals(original.values().get(option))) edits.remove(option);
        else edits.put(option, value);
        notice = "";
        error = false;
        updateButtons();
    }

    private void updateButtons() {
        invalid = null;
        for (var entry : edits.entrySet()) {
            try {
                entry.getKey().validate(entry.getValue());
            } catch (IllegalArgumentException e) {
                invalid = entry.getKey();
                break;
            }
        }
        reset.active = waiting == 0 && rows.options.stream().anyMatch(o -> !o.fallback.equals(value(o)));
        reset.setMessage(Component.literal(text(!query.isBlank() ? "reset_matches" : group.equals("all") ? "reset_all" : "reset")));
        close.setMessage(edits.isEmpty() ? CommonComponents.GUI_DONE : CommonComponents.GUI_CANCEL);
        close.active = waiting == 0;
        save.active = waiting == 0 && !edits.isEmpty() && invalid == null;
    }

    private void submit() {
        if (!save.active) return;
        var request = new ConfigMessage(Action.EDIT, original.revision(), edits, Map.of());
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
            boolean reconnect = edits.keySet().stream().anyMatch(o -> apply(o) == Apply.CONNECT);
            original = response;
            if (scope == Side.SERVER) remote = response;
            edits.clear();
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
        if (edits.isEmpty()) super.onClose();
        else minecraft.setScreen(new ConfirmScreen(discard -> minecraft.setScreen(discard ? null : this),
                Component.literal(text("discard")), Component.literal(text("unsaved", edits.size()))));
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        return (tabs != null && tabs.keyPressed(key)) || super.keyPressed(key, scan, modifiers);
    }

    private void addScopeTabs() {
        Tab server = new GridLayoutTab(Component.literal(text("server")));
        Tab client = new GridLayoutTab(Component.literal(text("client")));
        TabManager manager = new TabManager(this::addRenderableWidget, this::removeWidget) {
            @Override public void setCurrentTab(Tab tab, boolean sound) {
                Side target = tab == server ? Side.SERVER : Side.CLIENT;
                if (scope != target) {
                    if (waiting > 0) return;
                    if (!edits.isEmpty()) {
                        notice = text("save_first");
                        error = true;
                        return;
                    }
                    select(target);
                    rows = null;
                    rebuildWidgets();
                } else super.setCurrentTab(tab, sound);
            }
        };
        tabs = addRenderableWidget(TabNavigationBar.builder(manager, width).addTabs(server, client).build());
        tabs.arrangeElements();
        tabs.selectTab(scope == Side.SERVER ? 0 : 1, false);
    }

    @Override protected void init() {
        double scroll = rows == null ? 0 : rows.getScrollAmount();
        if (remote != null) addScopeTabs();
        else addRenderableWidget(new StringWidget(0, 7, width, 12, Component.literal(text(id(scope))), font));

        int w = Math.min(372, width - 36);
        int x = (width - w) / 2;
        var groups = new ArrayList<String>();
        groups.add("all");
        for (ConfigOption option : ConfigOption.values()) {
            String name = id(option.group);
            if (original.values().containsKey(option) && !groups.contains(name)) groups.add(name);
        }
        if (!groups.contains(group)) group = "all";
        int filterWidth = Math.min(148, w / 2);
        var filter = CycleButton.<String>builder(key -> Component.literal(text(key)))
                .withValues(groups).withInitialValue(group)
                .create(x, 29, filterWidth, 20, Component.literal(text("filter")), (button, next) -> {
                    group = next;
                    rows.refresh(0);
                });
        addRenderableWidget(filter);
        var search = new EditBox(font, x + filterWidth + 6, 29, w - filterWidth - 6, 20, Component.literal(text("search")));
        search.setMaxLength(100);
        search.setHint(Component.literal(text("search")).withStyle(ChatFormatting.GRAY));
        search.setValue(query);
        search.setResponder(raw -> {
            query = raw;
            rows.refresh(0);
        });
        addRenderableWidget(search);
        rows = addRenderableWidget(new SettingsList(minecraft, width, height - HEADER - FOOTER, w));

        int size = (w - 8) / 3;
        int y = height - 27;
        reset = addRenderableWidget(Button.builder(Component.empty(), b -> {
            for (var option : rows.options) edit(option, option.fallback);
            rows.refresh(rows.getScrollAmount());
        }).bounds(x, y, size, 20).build());
        close = addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(x + size + 4, y, w - size * 2 - 8, 20).build());
        save = addRenderableWidget(Button.builder(Component.literal(text("save")), b -> submit())
                .bounds(x + w - size, y, size, 20).build());
        rows.refresh(scroll);
    }

    private Apply apply(ConfigOption option) {
        return scope == Side.CLIENT || option.side == Side.CLIENT ? Apply.CONNECT : option.serverApply;
    }

    private static String show(ConfigOption option, String value) {
        return switch (option.kind) {
            case FLAG -> text(Boolean.parseBoolean(value) ? "on" : "off");
            case CONTROLLER -> value.equals("newreno") ? "NewReno" : value.toUpperCase(Locale.ROOT);
            case LIST -> value.isEmpty() ? text("empty") : value.length() > 80 ? value.substring(0, 77) + "..." : value;
            case INTEGER -> value;
        };
    }

    private String timing(ConfigOption option) {
        return text(original.running().containsKey(option) ? "pending" : id(apply(option)));
    }

    private Component help(ConfigOption option) {
        var tip = Component.literal(text(option.key)).withStyle(ChatFormatting.YELLOW)
                .append(Component.literal("\n" + text(option.key + ".help")).withStyle(ChatFormatting.WHITE))
                .append(Component.literal("\n" + timing(option) + " · " + text("default", show(option, option.fallback)))
                        .withStyle(ChatFormatting.GRAY));
        if (original.running().containsKey(option)) {
            tip.append(Component.literal("\n" + text("current", show(option, original.running().get(option))))
                    .withStyle(ChatFormatting.GOLD));
        }
        return tip.append(Component.literal("\n" + option.key).withStyle(ChatFormatting.DARK_GRAY));
    }

    @Override public void render(GuiGraphics g, int mx, int my, float delta) {
        super.render(g, mx, my, delta);
        if (rows.options.isEmpty()) g.drawCenteredString(font, text("no_results"), width / 2, HEADER + 16, 0xaaaaaa);
        String status = invalid != null ? text("bad", text(invalid.key)) : !notice.isEmpty() ? notice :
                !edits.isEmpty() ? text("unsaved", edits.size()) :
                !original.running().isEmpty() ? text("pending") : text("hint");
        int color = invalid != null || error ? 0xff5555 : !edits.isEmpty() || !original.running().isEmpty() ? 0xffcc55 : 0xcccccc;
        g.drawCenteredString(font, status, width / 2, height - 41, color);
    }

    private final class SettingsList extends ContainerObjectSelectionList<SettingRow> {
        private final int rowWidth;
        private final List<ConfigOption> options = new ArrayList<>();

        SettingsList(Minecraft game, int width, int height, int rowWidth) {
            super(game, width, height, HEADER, 28);
            this.rowWidth = rowWidth;
        }

        @Override public int getRowWidth() { return rowWidth; }

        void refresh(double scroll) {
            setFocused(null);
            clearEntries();
            options.clear();
            String needle = query.strip().toLowerCase(Locale.ROOT);
            ConfigOption.Group previous = null;
            for (ConfigOption option : ConfigOption.values()) {
                if (!original.values().containsKey(option)) continue;
                String category = id(option.group);
                if (!group.equals("all") && !group.equals(category)) continue;
                if (!needle.isEmpty() && !(text(option.key) + " " + option.key + " " + text(category))
                        .toLowerCase(Locale.ROOT).contains(needle)) continue;
                if (previous != option.group && group.equals("all")) addEntry(new Heading(text(category)));
                previous = option.group;
                options.add(option);
                addEntry(new OptionRow(option));
            }
            setClampedScrollAmount(scroll);
            updateButtons();
        }
    }

    private abstract static class SettingRow extends ContainerObjectSelectionList.Entry<SettingRow> {
        @Override public abstract List<? extends AbstractWidget> children();
        @Override public List<? extends AbstractWidget> narratables() { return children(); }
    }

    private final class Heading extends SettingRow {
        private final String label;

        Heading(String label) { this.label = label; }

        @Override public List<AbstractWidget> children() { return List.of(); }

        @Override public void render(GuiGraphics g, int index, int y, int x, int w, int h, int mx, int my,
                                     boolean hovered, float delta) {
            int mid = width / 2;
            int gap = font.width(label) / 2 + 9;
            g.fill(x, y + 13, mid - gap, y + 14, 0x55ffffff);
            g.fill(mid + gap, y + 13, x + w, y + 14, 0x55ffffff);
            g.drawCenteredString(font, label, mid, y + 9, 0xffff55);
        }
    }

    private final class OptionRow extends SettingRow {
        private final ConfigOption option;
        private final AbstractWidget field;
        private final Button restore;
        private final Component tooltip;
        private final List<AbstractWidget> controls;

        OptionRow(ConfigOption option) {
            this.option = option;
            tooltip = help(option);
            int space = rows.getRowWidth();
            int fieldWidth = option.kind == Kind.LIST ? space - 161 : Math.min(115, space / 3);
            field = control(option, fieldWidth);
            field.active = waiting == 0;
            field.setTooltip(Tooltip.create(tooltip));
            field.setTooltipDelay(Duration.ofMillis(450));
            restore = Button.builder(Component.translatable("controls.reset"), b -> {
                edit(option, option.fallback);
                rows.refresh(rows.getScrollAmount());
            }).size(48, 20).tooltip(Tooltip.create(Component.literal(text("default", show(option, option.fallback))))).build();
            controls = List.of(field, restore);
        }

        @Override public List<AbstractWidget> children() { return controls; }

        @Override public void render(GuiGraphics g, int index, int y, int x, int w, int h, int mx, int my,
                                     boolean hovered, float delta) {
            restore.setPosition(x + w - restore.getWidth(), y + 2);
            restore.active = waiting == 0 && !option.fallback.equals(value(option));
            field.setPosition(restore.getX() - 4 - field.getWidth(), y + 2);
            if (hovered && mx < field.getX()) setTooltipForNextRenderPass(tooltip);
            boolean bad = invalid == option;
            int labelColor = bad ? 0xff5555 : edits.containsKey(option) ? 0xffff55 : 0xffffff;
            int available = field.getX() - x - 5;
            String label = text(option.key);
            if (font.width(label) > available) label = font.plainSubstrByWidth(label, available - 8) + "...";
            g.drawString(font, label, x, y + 2, labelColor);
            String detail = timing(option);
            if (option.kind == Kind.INTEGER) detail += "  ·  " + option.min + "–" + option.max;
            int detailColor = original.running().containsKey(option) ? 0xffaa00 : 0xaaaaaa;
            g.drawString(font, font.width(detail) <= available ? detail : timing(option), x, y + 14, detailColor);
            if (field instanceof EditBox box) box.setTextColor(bad ? 0xff5555 : 0xe0e0e0);
            field.render(g, mx, my, delta);
            restore.render(g, mx, my, delta);
        }
    }

    private AbstractWidget control(ConfigOption option, int w) {
        String initial = value(option);
        Component label = Component.literal(text(option.key));
        if (option.kind == Kind.FLAG || option.kind == Kind.CONTROLLER) {
            var values = option.kind == Kind.FLAG ? List.of("true", "false") : List.of("bbr", "cubic", "newreno");
            return CycleButton.<String>builder(v -> Component.literal(show(option, v)).withStyle(
                            option.kind != Kind.FLAG ? ChatFormatting.WHITE : Boolean.parseBoolean(v)
                                    ? ChatFormatting.GREEN : ChatFormatting.RED))
                    .withValues(values).withInitialValue(initial).displayOnlyValue()
                    .withTooltip(v -> Tooltip.create(help(option)))
                    .create(0, 0, w, 20, label, (button, value) -> edit(option, value));
        }
        if (option.kind == Kind.INTEGER && option.max - option.min <= 32) {
            return new AbstractSliderButton(0, 0, w, 20, Component.literal(initial),
                    (Integer.parseInt(initial) - option.min) / (double) (option.max - option.min)) {
                private String number() { return Long.toString(option.min + Math.round(value * (option.max - option.min))); }
                @Override protected void updateMessage() { setMessage(Component.literal(number())); }
                @Override protected void applyValue() { edit(option, number()); }
            };
        }
        EditBox box = new EditBox(font, 0, 0, w, 20, label);
        box.setMaxLength(option.kind == Kind.LIST ? option.max : 11);
        box.setValue(initial);
        box.setEditable(waiting == 0);
        if (option.kind == Kind.LIST) box.setHint(Component.literal("example:tags").withStyle(ChatFormatting.GRAY));
        box.setResponder(raw -> edit(option, raw));
        return box;
    }
}
