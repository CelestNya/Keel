package dev.keel.core.nativeio;

import dev.keel.core.config.KeelConfig;
import dev.keel.core.server.QuicListeners;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.nio.ByteBuffer;
import java.util.Enumeration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuicServerTest {
    @BeforeAll
    static void loadLibrary() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()), () -> "load failed: " + NativeLibrary.failure());
    }

    @Test
    void refusingAcceptorClosesClientWithCodeOne() throws Exception {
        try (QuicServer server = QuicServer.bind(InetAddress.getLoopbackAddress(), 0, "bbr", (c, h, p) -> null)) {
            assertNotEquals(0, server.port());
            BlockingQueue<String> events = new LinkedBlockingQueue<>();
            long client = NativeBridge.quicConnect("127.0.0.1", server.port(), "keel.invalid", 0, 5000, 15,
                    new QuicConnectionListener() {
                        @Override public void onConnected() { events.add("connected"); }
                        @Override public void onData(ByteBuffer data) { events.add("data"); }
                        @Override public void onClosed(String reason) { events.add(reason); }
                    });
            ByteBuffer hello = ByteBuffer.allocateDirect(1);
            NativeBridge.quicSend(client, hello, 0, 1);

            assertEquals("connected", events.poll(10, TimeUnit.SECONDS));
            String reason = events.poll(10, TimeUnit.SECONDS);
            assertTrue(reason != null && reason.contains("code 1") && reason.contains("connection refused"), reason);
            NativeBridge.quicFree(client);
        }
    }

    @Test
    void bindingATakenPortFailsCleanly() throws Exception {
        try (QuicServer first = QuicServer.bind(InetAddress.getLoopbackAddress(), 0, "cubic", (c, h, p) -> null)) {
            assertThrows(NativeException.class,
                    () -> QuicServer.bind(InetAddress.getLoopbackAddress(), first.port(), "cubic", (c, h, p) -> null));
        }
    }

    @Test
    void hostLiteralNormalizesIpv6Scopes() throws Exception {
        assertEquals("0.0.0.0", NativeBridge.hostLiteral(InetAddress.getByName("0.0.0.0")));
        assertEquals("127.0.0.1", NativeBridge.hostLiteral(InetAddress.getByName("127.0.0.1")));
        assertEquals("0:0:0:0:0:0:0:1", NativeBridge.hostLiteral(InetAddress.getByName("::1")));

        Inet6Address epollWildcard = Inet6Address.getByAddress(null, new byte[16], 0);
        assertEquals("0:0:0:0:0:0:0:0%0", epollWildcard.getHostAddress());
        assertEquals("0:0:0:0:0:0:0:0", NativeBridge.hostLiteral(epollWildcard));

        Inet6Address scopedWildcard = Inet6Address.getByAddress(null, new byte[16], 2);
        assertEquals("0:0:0:0:0:0:0:0", NativeBridge.hostLiteral(scopedWildcard));

        byte[] loopbackV6 = InetAddress.getByName("::1").getAddress();
        Inet6Address epollLoopback = Inet6Address.getByAddress(null, loopbackV6, 0);
        assertEquals("0:0:0:0:0:0:0:1%0", epollLoopback.getHostAddress());
        assertEquals("0:0:0:0:0:0:0:1", NativeBridge.hostLiteral(epollLoopback));

        byte[] linkLocal = InetAddress.getByName("fe80::1").getAddress();
        Inet6Address numericLinkLocal = Inet6Address.getByAddress(null, linkLocal, 2);
        assertEquals("fe80:0:0:0:0:0:0:1%2", NativeBridge.hostLiteral(numericLinkLocal));

        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces != null && interfaces.hasMoreElements()) {
            NetworkInterface nif = interfaces.nextElement();
            Enumeration<InetAddress> addresses = nif.getInetAddresses();
            while (addresses.hasMoreElements()) {
                InetAddress candidate = addresses.nextElement();
                if (candidate instanceof Inet6Address && candidate.isLinkLocalAddress()
                        && ((Inet6Address) candidate).getScopeId() > 0) {
                    Inet6Address namedLinkLocal = Inet6Address.getByAddress(null, linkLocal, nif);
                    assertTrue(namedLinkLocal.getHostAddress().endsWith("%" + nif.getName()));
                    assertEquals("fe80:0:0:0:0:0:0:1%" + namedLinkLocal.getScopeId(),
                            NativeBridge.hostLiteral(namedLinkLocal));
                    return;
                }
            }
        }
    }

    @Test
    void bindsScopedIpv6WildcardAddresses() throws Exception {
        Inet6Address epollWildcard = Inet6Address.getByAddress(null, new byte[16], 0);
        assertEquals("0:0:0:0:0:0:0:0%0", epollWildcard.getHostAddress());
        try (QuicServer server = QuicListeners.open(KeelConfig.DEFAULTS, epollWildcard, 0, (c, h, p) -> null)) {
            assertNotNull(server);
            assertTrue(server.port() > 0);
            BlockingQueue<String> events = new LinkedBlockingQueue<>();
            try (QuicConnection client = QuicConnection.connect(
                    new InetSocketAddress(InetAddress.getByName("127.0.0.1"), server.port()),
                    "bbr", 5000, 15,
                    new QuicConnectionListener() {
                        @Override public void onConnected() { events.add("connected"); }
                        @Override public void onData(ByteBuffer data) { events.add("data"); }
                        @Override public void onClosed(String reason) { events.add(reason); }
                    })) {
                ByteBuffer hello = ByteBuffer.allocateDirect(1);
                client.send(hello);
                assertEquals("connected", events.poll(10, TimeUnit.SECONDS));
            }
        }

        for (String host : new String[]{"0:0:0:0:0:0:0:0%0", "::%0", "0.0.0.0", "127.0.0.1"}) {
            long handle = NativeBridge.quicBind(host, 0, 0, 15, (c, h, p) -> null);
            try {
                assertTrue(NativeBridge.quicServerPort(handle) > 0, "expected bound port for " + host);
            } finally {
                NativeBridge.quicServerClose(handle);
            }
        }

        for (String invalid : new String[]{"127.0.0.1%0", "fe80::1%", "[127.0.0.1]", "example.invalid"}) {
            assertThrows(NativeException.class,
                    () -> NativeBridge.quicBind(invalid, 0, 0, 15, (c, h, p) -> null),
                    "expected NativeException for " + invalid);
        }
    }

    @Test
    void connectsToScopedIpv6LoopbackWhenAvailable() throws Exception {
        byte[] loopbackV6 = InetAddress.getByName("::1").getAddress();
        Inet6Address epollLoopback = Inet6Address.getByAddress(null, loopbackV6, 0);
        assertEquals("0:0:0:0:0:0:0:1%0", epollLoopback.getHostAddress());
        QuicServer server;
        try {
            server = QuicServer.bind(epollLoopback, 0, "bbr", (c, h, p) -> null);
        } catch (NativeException unavailable) {
            // Skip if the host has IPv6 disabled, while still asserting the literal parsed cleanly.
            assertTrue(!unavailable.getMessage().contains("not an IP literal"), unavailable.getMessage());
            return;
        }
        try (QuicServer bound = server) {
            assertTrue(bound.port() > 0);
            BlockingQueue<String> events = new LinkedBlockingQueue<>();
            try (QuicConnection client = QuicConnection.connect(
                    new InetSocketAddress(epollLoopback, bound.port()),
                    "bbr", 5000, 15,
                    new QuicConnectionListener() {
                        @Override public void onConnected() { events.add("connected"); }
                        @Override public void onData(ByteBuffer data) { events.add("data"); }
                        @Override public void onClosed(String reason) { events.add(reason); }
                    })) {
                ByteBuffer hello = ByteBuffer.allocateDirect(1);
                client.send(hello);
                assertEquals("connected", events.poll(10, TimeUnit.SECONDS));
            }
        }
    }
}
