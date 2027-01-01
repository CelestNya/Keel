package dev.keel.legacy;

import dev.keel.netty.TrafficLabels;
import dev.keel.netty.TrafficTable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Client-only bridge to the game's scaled GUI, resource pack translations and font. */
final class LegacyPanel implements TrafficTable.Labels {
    private final Method translate, measure, width, height, push, scale, pop;
    private final MethodHandle draw, fill;
    private final Object settings;
    private final Field language;
    private final TrafficLabels fallback = new TrafficLabels();
    //? if launchwrapper {
    /*private final Constructor<?> resolution;
    private final Field displayWidth, displayHeight, guiScale;
    private int lastWidth, lastHeight, lastScale;
    private Object dimensions;
    *///?} else {
    private final Method window;
    //?}
    private Object measuredFont;
    private String noticeText;
    private boolean retrying;
    private int noticeWidth;

    LegacyPanel(Object settings) throws ReflectiveOperationException {
        this.settings = settings;
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        //? if launchwrapper {
        /*Class<?> game = Class.forName("net.minecraft.client.Minecraft");
        Class<?> size = Class.forName("net.minecraft.client.gui.ScaledResolution");
        Class<?> font = Class.forName("net.minecraft.client.gui.FontRenderer");
        displayWidth = game.getField("field_71443_c");
        displayHeight = game.getField("field_71440_d");
        guiScale = Class.forName("net.minecraft.client.settings.GameSettings").getField("field_74335_Z");
        width = size.getMethod("func_78326_a");
        height = size.getMethod("func_78328_b");
        *///?}
        //? if cpwfml {
        /*resolution = size.getConstructor(game, int.class, int.class);
        Method text = font.getMethod("func_78261_a", String.class, int.class, int.class, int.class);
        Class<?> gl = Class.forName("org.lwjgl.opengl.GL11");
        push = gl.getMethod("glPushMatrix");
        scale = gl.getMethod("glScalef", float.class, float.class, float.class);
        pop = gl.getMethod("glPopMatrix");
        *///?} else if launchwrapper {
        /*resolution = size.getConstructor(game);
        Method text = font.getMethod("func_175063_a", String.class, float.class, float.class, int.class);
        Class<?> gl = Class.forName("net.minecraft.client.renderer.GlStateManager");
        push = gl.getMethod("func_179094_E");
        scale = gl.getMethod("func_179152_a", float.class, float.class, float.class);
        pop = gl.getMethod("func_179121_F");
        *///?}
        //? if launchwrapper {
        /*measure = font.getMethod("func_78256_a", String.class);
        draw = lookup.unreflect(text)
                .asType(MethodType.methodType(int.class, Object.class, String.class, int.class, int.class, int.class));
        fill = lookup.unreflect(Class.forName("net.minecraft.client.gui.Gui").getMethod("func_73734_a",
                int.class, int.class, int.class, int.class, int.class));
        *///?} else {
        //? if fabric {
        /*Class<?> matrix = Class.forName("net.minecraft.class_4587");
        Class<?> font = Class.forName("net.minecraft.class_327");
        window = Class.forName("net.minecraft.class_310").getMethod("method_22683");
        width = window.getReturnType().getMethod("method_4486");
        height = window.getReturnType().getMethod("method_4502");
        push = matrix.getMethod("method_22903");
        scale = matrix.getMethod("method_22905", float.class, float.class, float.class);
        pop = matrix.getMethod("method_22909");
        measure = font.getMethod("method_1727", String.class);
        Method text = font.getMethod("method_1720", matrix, String.class, float.class, float.class, int.class);
        Method rect = Class.forName("net.minecraft.class_332").getMethod("method_25294", matrix,
                int.class, int.class, int.class, int.class, int.class);
        *///?} else {
        Class<?> matrix = Class.forName("com.mojang.blaze3d.matrix.MatrixStack");
        Class<?> font = Class.forName("net.minecraft.client.gui.FontRenderer");
        window = Class.forName("net.minecraft.client.Minecraft").getMethod("func_228018_at_");
        width = window.getReturnType().getMethod("func_198107_o");
        height = window.getReturnType().getMethod("func_198087_p");
        push = matrix.getMethod("func_227860_a_");
        scale = matrix.getMethod("func_227862_a_", float.class, float.class, float.class);
        pop = matrix.getMethod("func_227865_b_");
        measure = font.getMethod("func_78256_a", String.class);
        Method text = font.getMethod("func_238405_a_", matrix, String.class, float.class, float.class, int.class);
        Method rect = Class.forName("net.minecraft.client.gui.AbstractGui").getMethod("func_238467_a_", matrix,
                int.class, int.class, int.class, int.class, int.class);
        //?}
        draw = lookup.unreflect(text).asType(MethodType.methodType(int.class, Object.class, Object.class,
                String.class, float.class, float.class, int.class));
        fill = lookup.unreflect(rect).asType(MethodType.methodType(void.class, Object.class,
                int.class, int.class, int.class, int.class, int.class));
        //?}
        //? if fabric {
        /*translate = Class.forName("net.minecraft.class_1074").getMethod("method_4662", String.class, Object[].class);
        language = settings.getClass().getField("field_1883");
        *///?} else {
        translate = Class.forName("net.minecraft.client.resources.I18n").getMethod("func_135052_a", String.class, Object[].class);
        language = settings.getClass().getField("field_74363_ab");
        //?}
    }

    @Override public String get(String key, Object... args) {
        try {
            String translated = (String) translate.invoke(null, key, args);
            return key.equals(translated) ? fallback.get((String) language.get(settings), key, args) : translated;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(key, e);
        }
    }

    int pixels(String text) {
        try {
            return (int) measure.invoke(measuredFont, text);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    void font(Object font) { measuredFont = font; }

    void measure(Object font, TrafficTable table) {
        measuredFont = font;
        table.measure(this::pixels);
    }

    void rectangle(Object stack, int x, int y, int right, int bottom, int color) throws Throwable {
        //? if launchwrapper {
        /*fill.invokeExact(x, y, right, bottom, color);
        *///?} else {
        fill.invokeExact(stack, x, y, right, bottom, color);
        //?}
    }

    void text(Object stack, Object font, String value, int x, int y, int color) throws Throwable {
        //? if launchwrapper {
        /*draw.invoke(font, value, x, y, color);
        *///?} else {
        draw.invoke(font, stack, value, (float) x, (float) y, color);
        //?}
    }

    void render(Object game, Object font, Object stack, TrafficTable table,
                boolean notice, boolean recovering) throws ReflectiveOperationException {
        if (table != null && font != measuredFont) measure(font, table);
        //? if launchwrapper {
        /*int w = displayWidth.getInt(game), h = displayHeight.getInt(game), factor = guiScale.getInt(settings);
        if (dimensions == null || w != lastWidth || h != lastHeight || factor != lastScale) {
            lastWidth = w;
            lastHeight = h;
            lastScale = factor;
            dimensions = resolution.getParameterCount() == 1 ? resolution.newInstance(game) : resolution.newInstance(game, w, h);
        }
        *///?} else {
        Object dimensions = window.invoke(game);
        //?}
        int guiWidth = (int) width.invoke(dimensions), guiHeight = (int) height.invoke(dimensions);
        boolean pushed = false;
        try {
            if (notice) {
                if (noticeText == null || retrying != recovering || font != measuredFont) {
                    retrying = recovering;
                    noticeText = get(recovering ? "keel.recovery.retrying" : "keel.recovery.restored");
                    noticeWidth = (int) measure.invoke(font, noticeText);
                }
                int x = (guiWidth - noticeWidth) / 2, y = guiHeight - 87;
                rectangle(stack, x - 6, y, x + noticeWidth + 6, y + 15, 0xB0000000);
                text(stack, font, noticeText, x, y + 3, recovering ? 0xFFFFCC66 : 0xFF80E6AC);
            } else noticeText = null;
            if (table == null) return;
            float fit = table.scale(guiWidth, guiHeight);
            if (fit <= 0) return;
            if (fit < 1) {
                push.invoke(stack);
                pushed = true;
                scale.invoke(stack, fit, fit, 1f);
            }
            for (int r = 0; r < table.size(); r++) {
                TrafficTable.Row row = table.row(r);
                int y = row.y();
                for (int i = 0; i < row.columns(); i++) {
                    String text = row.cell(i);
                    if (!text.isEmpty()) text(stack, font, text, row.x(i), y, row.color(i));
                }
            }
        } catch (RuntimeException | Error error) {
            throw error;
        } catch (Throwable error) {
            throw new IllegalStateException(error);
        } finally {
            if (pushed) pop.invoke(stack);
        }
    }
}
