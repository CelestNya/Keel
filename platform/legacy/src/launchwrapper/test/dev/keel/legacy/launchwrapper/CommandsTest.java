package dev.keel.legacy.launchwrapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.*;

class CommandsTest {
    public interface ExtendedCommand {
        String name();
        default String node() { return "command." + name(); }
        default boolean allowed(String permission) { return permission.equals(node()); }
    }

    @Test void dispatchesInjectedInterfaceDefaultsIncludingNestedPermissionCalls() {
        ExtendedCommand proxy = (ExtendedCommand) Proxy.newProxyInstance(ExtendedCommand.class.getClassLoader(),
                new Class<?>[]{ExtendedCommand.class}, (self, method, args) -> {
                    if (method.getName().equals("name")) return "keel";
                    return Commands.invokeDefault(self, method, args);
                });
        assertEquals("command.keel", proxy.node());
        assertTrue(proxy.allowed("command.keel"));
        assertFalse(proxy.allowed("command.other"));
    }
}
