package dev.ascherslink.legacy.link;

import dev.ascherslink.legacy.config.AsConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ConnectRegistryTest {
    @TempDir Path game;
    private Object previousGameDir;
    private Properties previousMemorySnapshot;
    private boolean previousLoaded;
    private Map<Object, Object> previousRoutesSnapshot;
    private Map<Object, Object> previousFailsSnapshot;

    @BeforeEach void isolate() throws Exception {
        previousGameDir = get(AsConfig.class, null, "gameDir");
        previousLoaded = (Boolean) get(ConnectRegistry.class, null, "memoryLoaded");
        previousMemorySnapshot = new Properties();
        previousMemorySnapshot.putAll((Properties) get(ConnectRegistry.class, null, "memory"));
        previousRoutesSnapshot = new HashMap<>();
        previousRoutesSnapshot.putAll((Map<?, ?>) get(ConnectRegistry.class, null, "ROUTES"));
        previousFailsSnapshot = new HashMap<>();
        previousFailsSnapshot.putAll((Map<?, ?>) get(ConnectRegistry.class, null, "CONSECUTIVE_FAILS"));
        set(AsConfig.class, null, "gameDir", game);
        set(ConnectRegistry.class, null, "memory", new Properties());
        set(ConnectRegistry.class, null, "memoryLoaded", true);
        ((Map<?, ?>) get(ConnectRegistry.class, null, "ROUTES")).clear();
        ((Map<?, ?>) get(ConnectRegistry.class, null, "CONSECUTIVE_FAILS")).clear();
        attempt().remove();
    }

    @AfterEach void restore() throws Exception {
        set(AsConfig.class, null, "gameDir", previousGameDir);
        Properties memory = new Properties();
        memory.putAll(previousMemorySnapshot);
        set(ConnectRegistry.class, null, "memory", memory);
        set(ConnectRegistry.class, null, "memoryLoaded", previousLoaded);
        Map<Object, Object> routes = rawMap("ROUTES");
        routes.clear();
        routes.putAll(previousRoutesSnapshot);
        Map<Object, Object> fails = rawMap("CONSECUTIVE_FAILS");
        fails.clear();
        fails.putAll(previousFailsSnapshot);
        attempt().remove();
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

    @Test void overlappingAttemptsKeepTheirOwnRouteSnapshot() throws Exception {
        InetAddress address = InetAddress.getByAddress("127.0.0.1", new byte[]{127, 0, 0, 1});
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicReference<String> firstEndpoint = new AtomicReference<>();
        AtomicReference<String> secondEndpoint = new AtomicReference<>();

        ConnectRegistry.beginConnect("127.0.0.1", 25565, "127.0.0.1:25565", "127.0.0.1:25570");
        Thread first = new Thread(() -> {
            ready.countDown();
            await(go);
            firstEndpoint.set(ConnectRegistry.decide(address, 25565).udpText);
        }, "attempt-first");
        first.start();

        ConnectRegistry.beginConnect("127.0.0.1", 25565, "127.0.0.1:25565", "127.0.0.1:25571");
        Thread second = new Thread(() -> {
            ready.countDown();
            await(go);
            secondEndpoint.set(ConnectRegistry.decide(address, 25565).udpText);
        }, "attempt-second");
        second.start();

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        first.join(5000);
        second.join(5000);
        assertEquals("127.0.0.1:25570", firstEndpoint.get(), "first worker keeps the endpoint of its own attempt");
        assertEquals("127.0.0.1:25571", secondEndpoint.get(), "second worker uses the endpoint of its own attempt");
    }

    @Test void persistedFallbackKeyStoresTheFullPairNotAHash() throws Exception {
        ConnectRegistry.beginConnect("127.0.0.1", 25565, "127.0.0.1:25565", "127.0.0.1:25570");
        for (int i = 0; i < 3; i++) ConnectRegistry.recordOutcome("127.0.0.1:25565", "127.0.0.1:25570", false);
        Properties stored = new Properties();
        try (InputStream in = Files.newInputStream(game.resolve("config/ascherslink-linkcache.properties"))) {
            stored.load(in);
        }
        assertTrue(stored.containsKey("tcpOnlyUntil.127.0.0.1:25565|127.0.0.1:25570"),
                "memory must be keyed by the full canonical pair: " + stored.keySet());
    }

    @Test void endpointCanonicalisationSharesMemoryAcrossSpellings() {
        for (int i = 0; i < 3; i++) ConnectRegistry.recordOutcome("example.com:25565", "UDP.Example.COM:25570", false);
        assertEquals(1, ConnectRegistry.memoryCount());
        ConnectRegistry.recordOutcome("example.com:25565", "udp.example.com:25570", true);
        assertEquals(0, ConnectRegistry.memoryCount(), "host case must not create a second memory entry");

        for (int i = 0; i < 3; i++) ConnectRegistry.recordOutcome("127.0.0.1:25565", "127.0.0.1", false);
        assertEquals(1, ConnectRegistry.memoryCount());
        ConnectRegistry.recordOutcome("127.0.0.1:25565", "127.0.0.1:25565", true);
        assertEquals(0, ConnectRegistry.memoryCount(), "omitted default port must resolve to the same entry");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("timed out waiting on latch");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    @SuppressWarnings("unchecked")
    private static InheritableThreadLocal<Object> attempt() throws Exception {
        return (InheritableThreadLocal<Object>) get(ConnectRegistry.class, null, "ATTEMPT");
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> rawMap(String name) throws Exception {
        return (Map<Object, Object>) get(ConnectRegistry.class, null, name);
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
