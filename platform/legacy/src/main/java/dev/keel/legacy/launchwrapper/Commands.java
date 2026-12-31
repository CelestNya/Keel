package dev.keel.legacy.launchwrapper;

import dev.keel.legacy.Diagnostics;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/** ICommand changed its argument list in 1.12. Resolve the loader's production interface once. */
public final class Commands implements InvocationHandler {
    private final Method allowed;
    private final Method message;
    private final Class<?> text;
    private final Object server;

    private Commands(Object server) throws ReflectiveOperationException {
        this.server = server;
        Class<?> sender = Class.forName("net.minecraft.command.ICommandSender");
        allowed = sender.getMethod("func_70003_b", int.class, String.class);
        //? if cpwfml {
        text = Class.forName("net.minecraft.util.ChatComponentText");
        message = sender.getMethod("func_145747_a", Class.forName("net.minecraft.util.IChatComponent"));
        //?} else {
        /*text = Class.forName("net.minecraft.util.text.TextComponentString");
        message = sender.getMethod("func_145747_a", Class.forName("net.minecraft.util.text.ITextComponent"));
        *///?}
    }

    public static void register(Object manager, Object server) throws ReflectiveOperationException {
        Class<?> command = Class.forName("net.minecraft.command.ICommand");
        Object proxy = Proxy.newProxyInstance(command.getClassLoader(), new Class<?>[]{command}, new Commands(server));
        manager.getClass().getMethod("func_71560_a", command).invoke(manager, proxy);
    }

    private void reply(Object sender, String line) {
        try {
            message.invoke(sender, text.getConstructor(String.class).newInstance(line));
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    // Mods such as ServerUtilities add default methods to ICommand. Dynamic proxies
    // receive these calls too, including permission lookups with no arguments.
    static Object invokeDefault(Object self, Method method, Object[] args) throws Throwable {
        Class<?> owner = method.getDeclaringClass();
        MethodHandles.Lookup lookup;
        try {
            lookup = (MethodHandles.Lookup) MethodHandles.class
                    .getMethod("privateLookupIn", Class.class, MethodHandles.Lookup.class)
                    .invoke(null, owner, MethodHandles.lookup());
        } catch (NoSuchMethodException java8) {
            Constructor<MethodHandles.Lookup> constructor = MethodHandles.Lookup.class.getDeclaredConstructor(Class.class);
            constructor.setAccessible(true);
            lookup = constructor.newInstance(owner);
        }
        return lookup.unreflectSpecial(method, owner).bindTo(self).invokeWithArguments(args == null ? new Object[0] : args);
    }

    @Override public Object invoke(Object self, Method method, Object[] args) throws Throwable {
        if (method.isDefault()) return invokeDefault(self, method, args);
        switch (method.getName()) {
            case "hashCode": return System.identityHashCode(self);
            case "equals": return self == args[0];
            case "compareTo": return "keel".compareTo((String) self.getClass().getInterfaces()[0]
                    .getMethod("func_71517_b").invoke(args[0]));
            case "toString": case "func_71517_b": return "keel";
            case "func_71518_a": return "/keel " + String.join(" | ", Diagnostics.COMMANDS);
            case "func_71514_a": return Collections.emptyList();
            case "func_82358_a": return false;
            case "func_71519_b": case "func_184882_a": return allowed.invoke(args[args.length - 1], 2, "keel");
            case "func_71515_b": case "func_71516_a": case "func_184881_a": case "func_184883_a": break;
            default: throw new UnsupportedOperationException(method.toString());
        }
        int index = args[1] instanceof String[] ? 1 : 2;
        String[] words = (String[]) args[index];
        Object sender = args[index - 1];
        String cmd = words.length == 0 ? "status" : words[0];
        if (method.getReturnType() == List.class) {
            List<String> choices = words.length <= 1 ? Diagnostics.COMMANDS : cmd.equals("trace") ? Diagnostics.TRACE
                    : cmd.equals("packets") ? Diagnostics.PACKETS : Collections.emptyList();
            String prefix = words.length == 0 ? "" : words[words.length - 1];
            return choices.stream().filter(s -> s.startsWith(prefix)).collect(Collectors.toList());
        }
        if ((boolean) allowed.invoke(sender, cmd.equals("trace") ? 4 : 2, "keel")) {
            Diagnostics.run(cmd, words.length > 1 ? words[1] : "", index == 2 ? args[0] : server, line -> reply(sender, line));
        } else reply(sender, "Insufficient permission for /keel " + cmd);
        return null;
    }
}
