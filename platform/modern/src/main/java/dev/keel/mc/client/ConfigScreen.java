package dev.keel.mc.client;

import dev.keel.core.config.ConfigEditor;
import dev.keel.core.config.ConfigMessage;
import dev.keel.core.config.ConfigMessage.Action;
import dev.keel.core.config.ConfigOption;
import dev.keel.core.config.ConfigOption.Kind;
import dev.keel.core.config.ConfigOption.Side;
import dev.keel.mc.config.ConfigPayload;
import dev.keel.mc.config.ConfigServer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.EditBox;
//? if >=1.20.3 && <26.2 {
import net.minecraft.client.gui.components.tabs.GridLayoutTab;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
//?}
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.List;

import static dev.keel.core.config.ConfigEditor.id;

/** One native settings list for all Brigadier-era mapped targets. */
public final class ConfigScreen extends ConfigWidgets {
    private static final int HEADER = 58;
    private static final int FOOTER = 48;
    private SettingsList rows;
    private Button reset, close, save;

    private ConfigScreen(Minecraft game, ConfigMessage remote) {
        super(new ConfigEditor(ConfigServer.service(game.getSingleplayerServer()), I18n::get,
                game.hasSingleplayerServer(), remote));
    }

    public static void local() { open(new ConfigScreen(Minecraft.getInstance(), null)); }

    public static void receive(Object listener, ConfigMessage message) {
        Minecraft game = Minecraft.getInstance();
        game.execute(() -> {
            if (game.getConnection() != listener) return;
            var current = current();
            if (message.action == Action.OPEN && (current == null || current instanceof ChatScreen)) {
                open(new ConfigScreen(game, message));
            } else if (current instanceof ConfigScreen screen && screen.editor.receive(message)) {
                screen.refreshWidgets();
            } else if (message.action == Action.FAILED && current == null) {
                open(new ConfigScreen(game, message));
            }
        });
    }

    private void edit(ConfigOption option, String value) {
        editor.edit(option, value);
        updateButtons();
    }

    private void updateButtons() {
        reset.active = editor.canReset();
        reset.setMessage(literal(editor.resetLabel()));
        close.setMessage(editor.dirty() ? CommonComponents.GUI_CANCEL : CommonComponents.GUI_DONE);
        close.active = !editor.busy();
        save.active = editor.canSave();
    }

    private void submit() {
        var connection = minecraft.getConnection();
        if (connection == null) return;
        editor.submit(request -> connection.send(new ConfigPayload(request).toServer()));
        refreshWidgets();
    }

    @Override public void tick() {
        if (editor.tick()) refreshWidgets();
    }

    @Override public void onClose() {
        if (editor.busy()) return;
        if (!editor.dirty()) super.onClose();
        else open(new ConfirmScreen(discard -> open(discard ? null : this),
                literal(editor.text("discard")), literal(editor.unsaved())));
    }

    @Override public boolean isPauseScreen() { return false; }

    private void switchTo(Side target) {
        if (editor.select(target)) {
            rows = null;
            refreshWidgets();
        }
    }

    //? if >=1.20.3 && <26.2 {
    private TabNavigationBar tabs;

    //? if keyevent {
    /*@Override public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        return (tabs != null && tabs.keyPressed(event)) || super.keyPressed(event);
    }
    *///?} else {
    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        return (tabs != null && tabs.keyPressed(key)) || super.keyPressed(key, scan, modifiers);
    }
    //?}

    private void addScopeTabs() {
        Tab server = new GridLayoutTab(literal(editor.text("server")));
        Tab client = new GridLayoutTab(literal(editor.text("client")));
        TabManager manager = new TabManager(this::addRenderableWidget, this::removeWidget) {
            @Override public void setCurrentTab(Tab tab, boolean sound) {
                Side target = tab == server ? Side.SERVER : Side.CLIENT;
                if (editor.scope() != target) switchTo(target);
                else super.setCurrentTab(tab, sound);
            }
        };
        tabs = addRenderableWidget(TabNavigationBar.builder(manager, width).addTabs(server, client).build());
        tabs.arrangeElements();
        tabs.selectTab(editor.scope() == Side.SERVER ? 0 : 1, false);
    }
    //?} else {
    /*private void addScopeTabs() {
        int w = Math.min(174, width / 2 - 10);
        for (Side side : List.of(Side.SERVER, Side.CLIENT)) {
            int x = width / 2 + (side == Side.SERVER ? -w - 2 : 2);
            var tab = button(x, 4, w, literal(editor.text(id(side))), b -> switchTo(side));
            tab.active = editor.scope() != side;
            addRenderableWidget(tab);
        }
    }
    *///?}

    @Override protected void init() {
        double scroll = rows == null ? 0 : rows.offset();
        int w = Math.min(372, width - 36);
        // Earlier lists paint an opaque header and footer. Draw them before the controls.
        rows = addRenderableWidget(new SettingsList(minecraft, width, height - HEADER - FOOTER, w));
        if (editor.tabs()) addScopeTabs();
        int x = (width - w) / 2;
        int filterWidth = Math.min(148, w / 2);
        var filter = cycle(key -> literal(editor.text(key)), editor.groups(), editor.group())
                .create(x, 29, filterWidth, 20, literal(editor.text("filter")), (button, next) -> {
                    editor.filter(next, editor.query());
                    rows.refresh(0);
                });
        addRenderableWidget(filter);
        var search = new EditBox(font, x + filterWidth + 6, 29, w - filterWidth - 6, 20, literal(editor.text("search")));
        search.setMaxLength(100);
        search.setValue(editor.query());
        hint(search, editor.text("search"));
        search.setResponder(raw -> {
            hint(search, editor.text("search"));
            editor.filter(editor.group(), raw);
            rows.refresh(0);
        });
        addRenderableWidget(search);

        int size = (w - 8) / 3;
        int y = height - 27;
        reset = addRenderableWidget(button(x, y, size, literal(""), b -> {
            editor.reset();
            rows.refresh(rows.offset());
        }));
        close = addRenderableWidget(button(x + size + 4, y, w - size * 2 - 8, CommonComponents.GUI_DONE, b -> onClose()));
        save = addRenderableWidget(button(x + w - size, y, size, literal(editor.text("save")), b -> submit()));
        rows.refresh(scroll);
    }

    private Component help(ConfigOption option) {
        var tip = literal(editor.text(option.key)).withStyle(ChatFormatting.YELLOW)
                .append(literal("\n" + editor.text(option.key + ".help")).withStyle(ChatFormatting.WHITE))
                .append(literal("\n" + editor.timing(option) + " · " + editor.text("default", editor.show(option, option.fallback)))
                        .withStyle(ChatFormatting.GRAY));
        if (editor.pending(option)) {
            tip.append(literal("\n" + editor.text("current", editor.show(option, editor.running(option))))
                    .withStyle(ChatFormatting.GOLD));
        }
        return tip.append(literal("\n" + option.key).withStyle(ChatFormatting.DARK_GRAY));
    }

    private final class SettingsList extends ContainerObjectSelectionList<Row> {
        private final int rowWidth;

        SettingsList(Minecraft game, int width, int height, int rowWidth) {
            //? if <1.20.3 {
            /*super(game, width, height + HEADER + FOOTER, HEADER, HEADER + height, 28);
            *///?} else {
            super(game, width, height, HEADER, 28);
            //?}
            this.rowWidth = rowWidth;
        }

        @Override public int getRowWidth() { return rowWidth; }

        //? if <1.20.5 {
        /*@Override protected int getScrollbarPosition() { return (ConfigScreen.this.width + rowWidth) / 2 + 6; }
        *///?}

        double offset() {
            //? if >=1.21.4 {
            /*return scrollAmount();
            *///?} else {
            return getScrollAmount();
            //?}
        }

        void refresh(double scroll) {
            setFocused(null);
            clearEntries();
            ConfigOption.Group previous = null;
            for (ConfigOption option : editor.matches()) {
                if (previous != option.group && editor.group().equals("all")) {
                    addEntry(new Heading(editor.text(id(option.group))));
                }
                previous = option.group;
                addEntry(new OptionRow(option));
            }
            //? if >=1.21 && <1.21.4 {
            setClampedScrollAmount(scroll);
            //?} else {
            /*setScrollAmount(scroll);
            *///?}
            updateButtons();
        }
    }

    private final class Heading extends Row {
        private final String label;
        private int top;

        Heading(String label) { this.label = label; }

        @Override public List<AbstractWidget> children() { return List.of(); }

        @Override void layout(int x, int y, int w, int mx, boolean hovered) { top = y + 9; }

        @Override void draw(DrawText text) {
            text.at(label, (width - font.width(label)) / 2, top, 0xffffff55);
        }
    }

    private final class OptionRow extends Row {
        private final ConfigOption option;
        private final AbstractWidget field;
        private final Button restore;
        private final Component tooltip;
        private final List<AbstractWidget> controls;
        private int left, top, available;

        OptionRow(ConfigOption option) {
            this.option = option;
            tooltip = help(option);
            int space = rows.getRowWidth();
            int fieldWidth = option.kind == Kind.LIST ? space - 161 : Math.min(115, space / 3);
            field = control(option, fieldWidth);
            field.active = !editor.busy();
            restore = button(0, 0, 48, literal(I18n.get("controls.reset")), b -> {
                edit(option, option.fallback);
                rows.refresh(rows.offset());
            });
            //? if >=1.19.3 {
            field.setTooltip(net.minecraft.client.gui.components.Tooltip.create(tooltip));
            restore.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                    literal(editor.text("default", editor.show(option, option.fallback)))));
            //? if >=1.20.5 {
            field.setTooltipDelay(java.time.Duration.ofMillis(450));
            //?}
            //?}
            controls = List.of(field, restore);
        }

        @Override public List<AbstractWidget> children() { return controls; }

        @Override void layout(int x, int y, int w, int mx, boolean hovered) {
            left = x;
            top = y;
            int right = x + w - restore.getWidth();
            int input = right - 4 - field.getWidth();
            available = input - x - 5;
            position(restore, right, y + 2);
            restore.active = !editor.busy() && !option.fallback.equals(editor.value(option));
            position(field, input, y + 2);
            if (hovered && mx < input) tooltip(tooltip);
            if (field instanceof EditBox box) box.setTextColor(editor.invalid(option) ? 0xffff5555 : 0xffe0e0e0);
        }

        @Override void draw(DrawText text) {
            int labelColor = editor.invalid(option) ? 0xffff5555 : editor.changed(option) ? 0xffffff55 : 0xffffffff;
            String label = editor.text(option.key);
            if (font.width(label) > available) label = font.plainSubstrByWidth(label, available - 8) + "...";
            text.at(label, left, top + 2, labelColor);
            String detail = editor.detail(option);
            int detailColor = editor.pending(option) ? 0xffffaa00 : 0xffaaaaaa;
            text.at(font.width(detail) <= available ? detail : editor.timing(option), left, top + 14, detailColor);
        }
    }

    private AbstractWidget control(ConfigOption option, int w) {
        String initial = editor.value(option);
        Component label = literal(editor.text(option.key));
        var choices = editor.choices(option);
        if (!choices.isEmpty()) {
            return cycle(v -> literal(editor.show(option, v)).withStyle(
                            option.kind != Kind.FLAG ? ChatFormatting.WHITE : Boolean.parseBoolean(v)
                                    ? ChatFormatting.GREEN : ChatFormatting.RED), choices, initial)
                    .displayOnlyValue().create(0, 0, w, 20, label, (button, value) -> edit(option, value));
        }
        if (option.kind == Kind.INTEGER && option.max - option.min <= 32) {
            return new AbstractSliderButton(0, 0, w, 20, literal(initial),
                    (Integer.parseInt(initial) - option.min) / (double) (option.max - option.min)) {
                private String number() { return Long.toString(option.min + Math.round(value * (option.max - option.min))); }
                @Override protected void updateMessage() { setMessage(literal(number())); }
                @Override protected void applyValue() { edit(option, number()); }
            };
        }
        EditBox box = new EditBox(font, 0, 0, w, 20, label);
        box.setMaxLength(ConfigEditor.inputLength(option));
        box.setValue(initial);
        box.setEditable(!editor.busy());
        if (option.kind == Kind.LIST) hint(box, "example:tags");
        box.setResponder(raw -> {
            if (option.kind == Kind.LIST) hint(box, "example:tags");
            edit(option, raw);
        });
        return box;
    }
}
