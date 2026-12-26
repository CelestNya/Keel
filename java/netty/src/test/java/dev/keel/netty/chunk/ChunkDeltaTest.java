package dev.keel.netty.chunk;

import dev.keel.netty.chunk.storage.TerrainCell;
import dev.keel.netty.chunk.storage.TerrainRange;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class ChunkDeltaTest {
    private final TerrainHistory history = new TerrainHistory();
    private final ChunkStats sent = new ChunkStats();
    private final ChunkStats received = new ChunkStats();
    private final TerrainManifest manifest = new TerrainManifest(sent);
    private final ChunkEncoder encoder = new ChunkEncoder(manifest, history);
    private final TerrainSnapshot snapshot = new TerrainSnapshot();
    private final EmbeddedChannel client = new EmbeddedChannel(new ChunkDecoder(received, snapshot));
    private final EmbeddedChannel server = new EmbeddedChannel(manifest);

    @AfterEach
    void close() {
        client.finishAndReleaseAll();
        server.finishAndReleaseAll();
    }

    private static byte[] terrain() {
        byte[] data = new byte[2048];
        new Random(16).nextBytes(data);
        data[0] = 39;
        return data;
    }

    private void seed(byte[] data) {
        ChunkLayout layout = new ChunkLayout();
        layout.append(data.length, true);
        ByteBuf packet = Unpooled.buffer().writeBytes(data);
        try {
            ChunkStats other = new ChunkStats();
            new ChunkEncoder(new TerrainManifest(other), history).encode(packet, layout, other);
        } finally {
            packet.release();
        }
    }

    private ByteBuf encode(byte[] data) {
        ByteBuf packet = Unpooled.directBuffer().writeInt(17).skipBytes(4).writeBytes(data);
        ChunkLayout layout = new ChunkLayout();
        layout.append(data.length, true);
        encoder.encode(packet, layout, sent);
        assertEquals(17, packet.getInt(0));
        return packet;
    }

    private int exchange(byte[] data) {
        ByteBuf record = encode(data);
        int length = record.readableBytes();
        assertTrue(client.writeInbound(record));
        ByteBuf packet = client.readInbound();
        try {
            assertArrayEquals(data, ByteBufUtil.getBytes(packet));
            assertEquals(sent.deltas(), received.deltas());
            assertEquals(sent.retainedBytes(), received.retainedBytes());
            assertEquals(sent.hits(), received.hits());
        } finally {
            packet.release();
        }
        return length;
    }

    @Test
    void patchBecomesAReferenceWithoutMutatingTheOriginal() {
        byte[] original = terrain();
        exchange(original);
        byte[] changed = original.clone();
        changed[13]++;
        assertTrue(exchange(changed) < 40);
        assertTrue(exchange(changed) < 25);
        assertTrue(exchange(original) < 25);
        assertEquals(1, received.deltas());
        assertEquals(2, received.hits());
        assertEquals(4096, received.retainedBytes());
    }

    @Test
    void listenerHistoryRequiresAnAdvertisedOrLiveBase() {
        byte[] data = terrain();
        seed(data);
        data[12]++;
        assertTrue(exchange(data) > data.length);
        assertEquals(0, received.deltas());
    }

    @Test
    void resolvesAdvertisedBaseThenUsesSessionHistory() {
        byte[] data = terrain();
        TerrainCell cell = TerrainCell.at(0, 0);
        seed(data);
        snapshot.activate(entries -> assertFalse(server.writeInbound(Unpooled.buffer().writeInt(-1)
                .writeByte(15).writeBytes(TerrainManifest.identifiers(entries)))));
        snapshot.load(Collections.singletonList(new TerrainRange(cell, data.clone())));
        snapshot.observe(cell, new byte[0][]);
        data[9]++;
        data[23]++;
        assertTrue(exchange(data) < 50);
        data[24]++;
        assertTrue(exchange(data) < 40);
        assertEquals(2, received.deltas());
        assertTrue(exchange(terrain()) < 25);
        assertEquals(1, received.persistentHits());
    }

    @Test
    void identicalRangesShareDigestWorkButOnlyOfferedConnectionsUseDiskTokens() {
        byte[] original = terrain();
        seed(original);
        TerrainRange range = new TerrainRange(TerrainCell.at(0, 0), original);
        byte[] offer = TerrainManifest.identifiers(Collections.singletonList(range));
        assertFalse(server.writeInbound(Unpooled.buffer().writeInt(-1).writeByte(15).writeBytes(offer)));
        ByteBuf encoded = encode(original);
        try {
            assertEquals(1, sent.sharedRanges());
            assertEquals(1, sent.persistentHits());
            assertEquals(-1, encoded.getInt(encoded.readerIndex() + ChunkCache.HEADER + 2));
        } finally {
            encoded.release();
        }
        seed(original); // Fresh encoder with the same listener but no advertised tokens.
        TerrainHistory.Version version = new TerrainHistory.Version(0, 0, original, 0);
        assertSame(version.digest(), version.digest());
        assertEquals(0, new TerrainManifest(new ChunkStats()).lookup(original, version));
    }

    @Test
    void rejectsCorruptionBeforeDelivery() {
        byte[] data = terrain();
        exchange(data);
        data[0]++;
        ByteBuf patch = encode(data);
        patch.setByte(patch.writerIndex() - 1, data[0] + 1);
        reject(patch);
        assertEquals(1, received.packets());
    }

    @Test
    void rejectsDeltaWithoutBase() {
        ByteBuf packet = encode(terrain());
        int descriptor = packet.readerIndex() + ChunkCache.HEADER;
        packet.setShort(descriptor, packet.getUnsignedShort(descriptor) | ChunkLayout.DELTA);
        reject(packet);
    }

    private void reject(ByteBuf packet) {
        assertThrows(CorruptedFrameException.class, () -> client.writeInbound(packet));
        assertFalse(client.isOpen());
        assertNull(client.readInbound());
    }
}
