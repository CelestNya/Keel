package dev.nettest.core.nativeio;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
            long client = NativeBridge.quicConnect("127.0.0.1", server.port(), "nettest.invalid", 0, 5000,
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
}
