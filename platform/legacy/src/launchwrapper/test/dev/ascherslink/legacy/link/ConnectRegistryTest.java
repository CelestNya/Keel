package dev.ascherslink.legacy.link;

import dev.ascherslink.legacy.config.AsConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class ConnectRegistryTest {
    @TempDir Path game;
    private Object previousGameDir;
    private Object previousMemory;
    private boolean previousLoaded;
    private Map<?, ?> previousRoutes;
    private Map<?, ?> previousFails;

    @BeforeEach void isolate() throws Exception {
        previousGameDir = get(AsConfig.class, null, "gameDir");
        previousMemory = get(ConnectRegistry.class, null, "memory");
        previousLoaded = (Boolean) get(ConnectRegistry.class, null, "memoryLoaded");
        previousRoutes = (Map<?, ?>) get(ConnectRegistry.class, null, "ROUTES");
        previousFails = (Map<?, ?>) get(ConnectRegistry.class, null, "CONSECUTIVE_FAILS");
        set(AsConfig.class, null, "gameDir", game);
        set(ConnectRegistry.class, null, "memory", new Properties());
        set(ConnectRegistry.class, null, "memoryLoaded", true);
        ((Map<?, ?>) previousRoutes).clear();
        ((Map<?, ?>) previousFails).clear();
    }

    @AfterEach void restore() throws Exception {
        set(AsConfig.class, null, "gameDir", previousGameDir);
        set(ConnectRegistry.class, null, "memory", previousMemory);
        set(ConnectRegistry.class, null, "memoryLoaded", previousLoaded);
        ((Map<?, ?>) previousRoutes).clear();
        ((Map<?, ?>) previousFails).clear();
    }

    @Test void fallbackMemoryIsScopedToMainAndUdpPair() throws Exception {
        ConnectRegistry.beginConnect("127.0.0.1", 25565, "127.0.0.1:25565", "127.0.0.1:25570");
        InetAddress address = InetAddress.getByAddress("127.0.0.1", new byte[]{127, 0, 0, 1});
        String main = "127.0.0.1:25565";
        String endpoint = "127.0.0.1:25570";

        for (int i = 0; i < 3; i++) ConnectRegistry.recordOutcome(main, endpoint, false);
        assertTrue(ConnectRegistry.decide(address, 25565).preferTcp, "three QUIC misses on this pair prefer TCP");

        ConnectRegistry.beginConnect("127.0.0.1", 25565, "127.0.0.1:25565", "127.0.0.1:25571");
        assertFalse(ConnectRegistry.decide(address, 25565).preferTcp,
                "the same main address with a different UDP endpoint keeps QUIC first");
        ConnectRegistry.beginConnect("127.0.0.1", 25565, "127.0.0.1:25565", null);
        assertFalse(ConnectRegistry.decide(address, 25565).preferTcp,
                "a plain connection without a UDP endpoint has its own memory");
        assertEquals(1, ConnectRegistry.memoryCount(), "only the failed pair is remembered");

        ConnectRegistry.beginConnect("127.0.0.1", 25565, "127.0.0.1:25565", endpoint);
        ConnectRegistry.recordOutcome(main, endpoint, true);
        assertFalse(ConnectRegistry.decide(address, 25565).preferTcp, "QUIC success clears this pair's fallback memory");
        assertEquals(0, ConnectRegistry.memoryCount());
    }

    @Test void explicitEndpointRemembersItsOwnFailures() throws Exception {
        ConnectRegistry.beginConnect("127.0.0.1", 25565, "127.0.0.1:25565", "127.0.0.1:25570");
        InetAddress address = InetAddress.getByAddress("127.0.0.1", new byte[]{127, 0, 0, 1});
        for (int i = 0; i < 3; i++) ConnectRegistry.recordOutcome("127.0.0.1:25565", "127.0.0.1:25570", false);
        assertTrue(ConnectRegistry.decide(address, 25565).preferTcp,
                "an explicit endpoint uses the same pair-scoped memory");
    }

    @Test void clearMemoryRemovesEveryPair() throws Exception {
        ConnectRegistry.beginConnect("127.0.0.1", 25565, "127.0.0.1:25565", "127.0.0.1:25570");
        for (int i = 0; i < 3; i++) ConnectRegistry.recordOutcome("127.0.0.1:25565", "127.0.0.1:25570", false);
        assertEquals(1, ConnectRegistry.memoryCount());
        ConnectRegistry.clearMemory();
        assertEquals(0, ConnectRegistry.memoryCount());
    }

    private static Object get(Class<?> owner, Object instance, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }

    private static void set(Class<?> owner, Object instance, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(instance, value);
    }
}
