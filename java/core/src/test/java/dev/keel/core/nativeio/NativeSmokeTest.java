package dev.keel.core.nativeio;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** End-to-end checks of the JNI boundary against the real native library. */
class NativeSmokeTest {
    @BeforeAll
    static void loadLibrary() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()), () -> "load failed: " + NativeLibrary.failure());
    }

    @Test
    void sessionsRoundTripThroughJni() throws Exception {
        try (NativeSession client = NativeSession.client(NativeSession.ALGORITHM_ZSTD, 3, 20, 24);
             NativeSession server = NativeSession.server(NativeSession.ALGORITHM_ZSTD, 3, 20, 24)) {
            byte[] payload = "minecraft:handshake".getBytes(StandardCharsets.UTF_8);
            client.write(direct(payload), 0, payload.length);

            ByteBuffer wire = drainWire(client);
            assertEquals(payload.length, server.read(wire, 0, wire.capacity()));
            assertArrayEquals(payload, drainApp(server));
            assertTrue(server.pendingWire() > 0, "server hello must be queued");
            assertEquals(payload.length, server.stats()[2]);
        }
    }

    @Test
    void errorsSurfaceAsNativeExceptions() throws Exception {
        try (NativeSession server = NativeSession.server(NativeSession.ALGORITHM_ZSTD, 3, 20, 24)) {
            ByteBuffer vanilla = direct(new byte[] {0x10, 0x00, 0x05});
            NativeException error = assertThrows(NativeException.class, () -> server.read(vanilla, 0, 3));
            assertTrue(error.getMessage().contains("magic"), error.getMessage());
        }
        assertThrows(NativeException.class, () -> NativeSession.client(NativeSession.ALGORITHM_ZSTD, 99, 20, 24));
    }

    @Test
    void quicLoopbackEchoes() throws Exception {
        long server = NativeBridge.quicBind("127.0.0.1", 0, 0, 15, (connection, host, port) -> new Echo(connection));
        try {
            BlockingQueue<Object> events = new LinkedBlockingQueue<>();
            long client = NativeBridge.quicConnect("127.0.0.1", NativeBridge.quicServerPort(server), "keel.invalid",
                    0, 5000, 15, new Recorder(events));
            byte[] payload = "ping".getBytes(StandardCharsets.UTF_8);
            NativeBridge.quicSend(client, direct(payload), 0, payload.length);

            assertEquals("connected", events.poll(10, TimeUnit.SECONDS));
            Object echoed = events.poll(10, TimeUnit.SECONDS);
            assertNotNull(echoed);
            assertArrayEquals(payload, (byte[]) echoed);

            QuicConnection connection = new QuicConnection(client);
            QuicStats stats = connection.stats();
            assertNotNull(stats);
            assertTrue(stats.rttMicros() > 0 && stats.rttMicros() < 1_000_000, "rtt " + stats.rttMicros());
            assertTrue(stats.minRttMicros() <= stats.rttMicros());
            assertTrue(stats.sentPackets() > 0 && stats.udpBytesSent() > 0 && stats.udpBytesReceived() > 0);
            assertTrue(stats.udpDatagrams() >= 2);
            assertTrue(stats.congestionWindow() > 0 && stats.mtu() >= 1200, "mtu " + stats.mtu());

            long received = stats.udpBytesReceived();
            NativeBridge.quicSend(client, direct(payload), 0, payload.length);
            assertArrayEquals(payload, (byte[]) events.poll(10, TimeUnit.SECONDS));
            assertTrue(connection.stats().udpBytesReceived() > received);
            assertEquals(received, stats.udpBytesReceived(), "A second sample must not change the first");

            // Hold the same monitor as writeSession without depending on codec speed.
            FutureTask<QuicStats> sample = new FutureTask<>(connection::stats);
            try {
                synchronized (connection) {
                    new Thread(sample, "concurrent QUIC stats").start();
                    assertNotNull(sample.get(5, TimeUnit.SECONDS));
                }
            } finally {
                connection.close();
            }
            assertEquals("closed: closed locally", events.poll(10, TimeUnit.SECONDS));
            connection.close();
            assertNull(connection.stats());
            assertThrows(IllegalStateException.class, () -> connection.send(direct(payload)));
        } finally {
            NativeBridge.quicServerClose(server);
        }
    }

    private static ByteBuffer direct(byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length);
        buffer.put(bytes);
        return buffer;
    }

    private static ByteBuffer drainWire(NativeSession session) throws NativeException {
        ByteBuffer buffer = ByteBuffer.allocateDirect(session.pendingWire());
        session.drainWire(buffer, 0, buffer.capacity());
        return buffer;
    }

    private static byte[] drainApp(NativeSession session) throws NativeException {
        ByteBuffer buffer = ByteBuffer.allocateDirect(session.pendingApp());
        session.drainApp(buffer, 0, buffer.capacity());
        byte[] bytes = new byte[buffer.capacity()];
        buffer.get(bytes);
        return bytes;
    }

    private static final class Echo implements QuicConnectionListener {
        private final long connection;

        Echo(long connection) {
            this.connection = connection;
        }

        @Override
        public void onConnected() {
        }

        @Override
        public void onData(ByteBuffer data) {
            try {
                NativeBridge.quicSend(connection, data, 0, data.remaining());
            } catch (NativeException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void onClosed(String reason) {
            NativeBridge.quicFree(connection);
        }
    }

    private static final class Recorder implements QuicConnectionListener {
        private final BlockingQueue<Object> events;

        Recorder(BlockingQueue<Object> events) {
            this.events = events;
        }

        @Override
        public void onConnected() {
            events.add("connected");
        }

        @Override
        public void onData(ByteBuffer data) {
            byte[] bytes = new byte[data.remaining()];
            data.get(bytes);
            events.add(bytes);
        }

        @Override
        public void onClosed(String reason) {
            events.add("closed: " + reason);
        }
    }
}
