package dev.keel.legacy;

import java.lang.reflect.Method;

/** Production-name adapter for the 1.16.5 Brigadier source. */
public final class CommandSource {
    private CommandSource() {}

    public static boolean allowed(Object source, int level) {
        try {
            //? if fabric {
            /*String check = "method_9259";
            *///?} else {
            String check = "func_197034_c";
            //?}
            return (boolean) source.getClass().getMethod(check, int.class).invoke(source, level);
        } catch (ReflectiveOperationException error) {
            return false;
        }
    }

    public static int run(Object source, String cmd, String arg) {
        if (!allowed(source, cmd.equals("trace") ? 4 : 2)) return 0;
        try {
            //? if fabric {
            /*Class<?> text = Class.forName("net.minecraft.class_2585");
            Method send = source.getClass().getMethod("method_9226", Class.forName("net.minecraft.class_2561"), boolean.class);
            Object server = source.getClass().getMethod("method_9211").invoke(source);
            *///?} else {
            Class<?> text = Class.forName("net.minecraft.util.text.StringTextComponent");
            Method send = source.getClass().getMethod("func_197030_a", Class.forName("net.minecraft.util.text.ITextComponent"), boolean.class);
            Object server = source.getClass().getMethod("func_197028_i").invoke(source);
            //?}
            return Diagnostics.run(cmd, arg, server, line -> {
                try {
                    send.invoke(source, text.getConstructor(String.class).newInstance(line), false);
                } catch (ReflectiveOperationException error) {
                    throw new IllegalStateException(error);
                }
            });
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }
}
