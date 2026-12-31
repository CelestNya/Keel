package dev.ascherslink.legacy.command;

import dev.ascherslink.legacy.AschersLink;
import dev.ascherslink.legacy.config.AsConfig;
import dev.ascherslink.legacy.hook.ServerHooks;
import dev.keel.legacy.Diagnostics;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** /ascherslink status|reload|get|set|reset|trace command registered on 1.7.10 ServerCommandManager. */
public final class AschersCommand implements InvocationHandler {
    private static final List<String> SUBS = Arrays.asList("status", "reload", "get", "set", "reset", "trace");
    private static final List<String> TRACE_SUBS = Arrays.asList("start", "stop", "status");

    private static Method allowedMethod;
    private static Method messageMethod;
    private static Constructor<?> textCtor;
    private static volatile Map<String, String> undoSnapshot;
    private static volatile long undoExpiresAt;

    private final Object server;

    private AschersCommand(Object server) throws ReflectiveOperationException {
        Object target = server;
        if (target == null) {
            try {
                target = Class.forName("net.minecraft.server.MinecraftServer").getMethod("func_71276_C").invoke(null);
            } catch (Throwable ignored) {
                // Server may not be started yet.
            }
        }
        this.server = target;
        Class<?> sender = Class.forName("net.minecraft.command.ICommandSender");
        allowedMethod = sender.getMethod("func_70003_b", int.class, String.class);
        textCtor = Class.forName("net.minecraft.util.ChatComponentText").getConstructor(String.class);
        messageMethod = sender.getMethod("func_145747_a", Class.forName("net.minecraft.util.IChatComponent"));
    }

    public static void register(Object manager, Object server) {
        try {
            if (manager == null) return;
            Class<?> command = Class.forName("net.minecraft.command.ICommand");
            Object proxy = Proxy.newProxyInstance(command.getClassLoader(), new Class<?>[]{command},
                    new AschersCommand(server));
            manager.getClass().getMethod("func_71560_a", command).invoke(manager, proxy);
        } catch (Throwable failure) {
            System.err.println("[AschersLink] Failed to register /ascherslink command: " + failure);
        }
    }

    private void reply(Object sender, String line) throws ReflectiveOperationException {
        messageMethod.invoke(sender, textCtor.newInstance(line));
    }

    private boolean allowed(Object sender, int level) throws ReflectiveOperationException {
        return (Boolean) allowedMethod.invoke(sender, level, "ascherslink");
    }

    @Override public Object invoke(Object self, Method method, Object[] args) throws Throwable {
        switch (method.getName()) {
            case "hashCode": return System.identityHashCode(self);
            case "equals": return self == args[0];
            case "compareTo": return "ascherslink".compareTo(invokeOther(args[0]));
            case "toString":
            case "func_71517_b": return "ascherslink";
            case "func_71518_a": return "/ascherslink status|reload|get|set|reset|trace";
            case "func_71514_a": return Collections.singletonList("al");
            case "func_82358_a": return false;
            case "func_71519_b": return true;
            case "func_71516_a":
                String[] words = (String[]) args[1];
                List<String> choices = words.length <= 1 ? SUBS
                        : "trace".equals(words[0]) ? TRACE_SUBS
                        : Arrays.asList("level", "compression", "chunkCache", "pacing.enabled", "fcc.level");
                String prefix = words.length == 0 ? "" : words[words.length - 1];
                return choices.stream().filter(s -> s.startsWith(prefix)).collect(Collectors.toList());
            case "func_71515_b":
                run(args[0], (String[]) args[1]);
                return null;
            default: return null;
        }
    }

    private static String invokeOther(Object other) {
        try {
            return (String) other.getClass().getMethod("func_71517_b").invoke(other);
        } catch (Throwable t) {
            return "";
        }
    }

    private void run(Object sender, String[] words) throws ReflectiveOperationException {
        String sub = words.length == 0 ? "status" : words[0].toLowerCase(java.util.Locale.ROOT);
        if (!allowed(sender, sub.equals("status") || sub.equals("get") ? 2 : 4)) {
            reply(sender, "权限不足（需要管理员权限 4）");
            return;
        }
        switch (sub) {
            case "status":
                for (String line : AschersLink.statusLines()) reply(sender, line);
                reply(sender, AschersLink.linkMemoryLine());
                break;
            case "reload":
                AschersLink.reloadAll();
                reply(sender, "AschersLink 配置已重新加载并应用（[新连接]/[重开世界]项按原时机生效）");
                break;
            case "get":
                if (words.length < 2) {
                    reply(sender, "用法: /ascherslink get <keel键名或fcc.level>");
                } else {
                    String key = words[1];
                    String val = key.startsWith("fcc.")
                            ? String.valueOf(AsConfig.advancedInt(key, 6, 1, 12))
                            : AsConfig.getEffectiveKeel(key);
                    reply(sender, key + " = " + (val.isEmpty() ? "(非 Keel 键)" : val));
                }
                break;
            case "set":
                if (words.length < 3) {
                    reply(sender, "用法: /ascherslink set <advanced键名，如 compression.level> <值>（加前缀 client: 写客户端侧）");
                    return;
                }
                try {
                    boolean clientSide = words[1].startsWith("client:");
                    String key = clientSide ? words[1].substring(7) : words[1];
                    AsConfig.setAdvanced(!clientSide, key, words[2]);
                    reply(sender, "已写入 " + (clientSide ? "客户端" : "服务端") + " advanced." + key + " = " + words[2] + "（支持热更新的项已即时生效）");
                } catch (Exception error) {
                    reply(sender, "写入失败: " + error);
                }
                break;
            case "reset":
                if (words.length >= 2 && "undo".equals(words[1]) && undoSnapshot != null
                        && System.currentTimeMillis() <= undoExpiresAt) {
                    try {
                        AsConfig.restoreAdvanced(true, undoSnapshot);
                        undoSnapshot = null;
                        reply(sender, "已撤销高级配置重置");
                    } catch (Exception error) {
                        reply(sender, "撤销失败: " + error);
                    }
                    return;
                }
                try {
                    undoSnapshot = AsConfig.resetAdvanced(true);
                    undoExpiresAt = System.currentTimeMillis() + 3000L;
                    reply(sender, "已清空 advanced.* 差值（3 秒内输入 /ascherslink reset undo 撤销）");
                } catch (Exception error) {
                    reply(sender, "重置失败: " + error);
                }
                break;
            case "trace":
                String arg = words.length > 1 ? words[1] : "status";
                Diagnostics.run("trace", arg, server, line -> {
                    try {
                        reply(sender, line);
                    } catch (ReflectiveOperationException error) {
                        throw new IllegalStateException(error);
                    }
                });
                break;
            default:
                reply(sender, "可用子命令: " + new ArrayList<>(SUBS));
                break;
        }
    }
}
