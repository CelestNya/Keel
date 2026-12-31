package dev.ascherslink.legacy.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** Cached reflection access for protected/non-owned fields on vanilla GUI classes. */
final class GuiAccess {
    private static final ConcurrentHashMap<String, Field> FIELDS = new ConcurrentHashMap<>();

    private GuiAccess() {}

    static Field field(Class<?> type, String name) throws NoSuchFieldException {
        String key = type.getName() + "#" + name;
        Field cached = FIELDS.get(key);
        if (cached != null) return cached;
        Class<?> cur = type;
        while (cur != null) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                FIELDS.put(key, f);
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    @SuppressWarnings("unchecked")
    static List<GuiButton> buttons(GuiScreen gui) {
        try {
            return (List<GuiButton>) field(GuiScreen.class, "field_146292_n").get(gui);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("buttonList unavailable", e);
        }
    }

    static Minecraft mc() { return Minecraft.func_71410_x(); }

    static FontRenderer font() { return mc().field_71466_p; }

    static void setButtonWidth(GuiButton b, int width) {
        try {
            field(GuiButton.class, "field_146120_f").setInt(b, width);
        } catch (ReflectiveOperationException ignored) {
            // Fallback: leave width unchanged.
        }
    }

    static void setFieldPos(GuiTextField f, int x, int y) {
        try {
            field(GuiTextField.class, "field_146209_f").setInt(f, x);
            field(GuiTextField.class, "field_146210_g").setInt(f, y);
        } catch (ReflectiveOperationException ignored) {
            // Keep original position if field layout differs.
        }
    }

    static GuiButton findButton(GuiScreen gui, int id) {
        for (GuiButton b : buttons(gui)) {
            if (b != null && b.field_146127_k == id) return b;
        }
        return null;
    }

    static Object readField(Object target, String name) {
        try {
            return field(target.getClass(), name).get(target);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }
}
