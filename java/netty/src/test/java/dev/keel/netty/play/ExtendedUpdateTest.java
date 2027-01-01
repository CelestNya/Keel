package dev.keel.netty.play;

import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.VarInts;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static dev.keel.netty.play.PlayCompression.*;
import static org.junit.jupiter.api.Assertions.*;

class ExtendedUpdateTest {
    @BeforeAll static void load() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
    }

    private enum Work { LARGE, RESIZE, LARGE_RESIZE, CHURN, GZIP, RANDOM, CONSTANT }

    @Test void compareFinalBytes() throws Exception {
        for (Work work : Work.values()) {
            int before = replay(work, PATCH);
            int after = replay(work, TILE);
            System.out.println(work + " " + before + " -> " + after);
            if (work == Work.RANDOM || work == Work.CONSTANT) assertEquals(before, after);
            else assertTrue(after < before, work.name());
        }
    }

    private static int replay(Work work, int lastTag) throws Exception {
        Random rng = new Random(704);
        PlayCompression sender = new PlayCompression(true, false, lastTag);
        EmbeddedChannel peer = new EmbeddedChannel(new PlayDecoder(false, lastTag));
        ByteBuf batch = Unpooled.directBuffer();
        boolean big = work == Work.LARGE || work == Work.LARGE_RESIZE || work == Work.RANDOM;
        byte[][] state = new byte[12][big ? 8192 : 384];
        for (byte[] data : state) rng.nextBytes(data);
        try (NativeSession session = NativeSession.client(1, 6, 20, 24)) {
            for (int tick = 0; tick < 96; tick++) {
                for (int i = 0; i < state.length; i++) {
                    byte[] data = state[i];
                    ByteBuf packet = Unpooled.directBuffer().writeInt(417).skipBytes(4);
                    if (work == Work.GZIP) {
                        packet.writeByte(53).writeInt(i).writeShort(65).writeInt(-1).writeByte(1);
                        byte[] gzip = gzip(data, tick);
                        packet.writeShort(gzip.length).writeBytes(gzip);
                    } else {
                        if (work == Work.RANDOM || work == Work.CHURN && tick % 2 == 0) rng.nextBytes(data);
                        int extra = work == Work.RESIZE || work == Work.LARGE_RESIZE ? tick % 7 : 0;
                        packet.writeByte(24).writeByte(10).writeBytes("demo:power".getBytes(StandardCharsets.US_ASCII))
                                .writeLong(i).writeBytes(data, 0, 128).writeInt(work == Work.CONSTANT ? 0 : tick)
                                .writeZero(extra).writeBytes(data, 128, data.length - 128);
                    }
                    byte[] expected = ByteBufUtil.getBytes(packet);
                    sender.encode(work == Work.GZIP ? "block_entity_data" : "custom_payload", packet);
                    assertEquals(417, packet.getInt(0));
                    VarInts.write(batch, packet.readableBytes());
                    batch.writeBytes(packet, packet.readerIndex(), packet.readableBytes());
                    assertTrue(peer.writeInbound(packet));
                    ByteBuf decoded = peer.readInbound();
                    try {
                        byte[] actual = ByteBufUtil.getBytes(decoded);
                        if (work == Work.GZIP) {
                            assertArrayEquals(Arrays.copyOf(expected, 12), Arrays.copyOf(actual, 12));
                            assertEquals(actual.length - 14, decoded.getUnsignedShort(decoded.readerIndex() + 12));
                            assertArrayEquals(inflate(expected), inflate(actual));
                        } else assertArrayEquals(expected, actual);
                    } finally { decoded.release(); }
                }
                session.write(batch.nioBuffer(), 0, batch.readableBytes());
                batch.clear();
            }
            return session.pendingWire();
        } finally {
            batch.release();
            peer.finishAndReleaseAll();
        }
    }

    private static byte[] gzip(byte[] data, int tick) throws Exception {
        ByteBuf nbt = Unpooled.buffer().writeByte(10).writeShort(0).writeByte(3).writeShort(6)
                .writeBytes("energy".getBytes(StandardCharsets.US_ASCII)).writeInt(tick)
                .writeByte(7).writeShort(5).writeBytes("items".getBytes(StandardCharsets.US_ASCII))
                .writeInt(data.length).writeBytes(data).writeByte(0);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(ByteBufUtil.getBytes(nbt));
        } finally { nbt.release(); }
        return bytes.toByteArray();
    }

    private static byte[] inflate(byte[] packet) throws Exception {
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(packet, 14, packet.length - 14))) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = gzip.read(buffer)) >= 0;) bytes.write(buffer, 0, n);
            return bytes.toByteArray();
        }
    }

    @Test void coldSlotsPauseAndResumeWithoutAReceiverReset() {
        PlayCompression sender = new PlayCompression(true, false, LARGE_SPLICE);
        EmbeddedChannel peer = new EmbeddedChannel(new PlayDecoder(false, LARGE_SPLICE));
        try {
            for (int i = 0; i < 24; i++) {
                byte[] bytes = new byte[256];
                Arrays.fill(bytes, 16, 256, (byte) Math.min(i / 2, 2));
                bytes[15] = (byte) i;
                ByteBuf packet = Unpooled.buffer().writeBytes(bytes);
                sender.encode("block_entity_data", packet);
                if (i >= 5 && i <= 12) assertEquals(0, packet.getUnsignedByte(0));
                if (i > 15) assertEquals(PATCH, packet.getUnsignedByte(0));
                assertTrue(peer.writeInbound(packet));
                ByteBuf decoded = peer.readInbound();
                try { assertArrayEquals(bytes, ByteBufUtil.getBytes(decoded)); }
                finally { decoded.release(); }
            }
        } finally { peer.finishAndReleaseAll(); }
    }

    @Test void escapeOnlyWithNegotiatedTags() {
        for (int last : new int[]{PATCH, LARGE_SPLICE, TILE}) {
            PlayCompression sender = new PlayCompression(true, false, last);
            EmbeddedChannel peer = new EmbeddedChannel(new PlayDecoder(false, last));
            try {
                for (int id = LARGE_SEED; id <= TILE; id++) {
                    ByteBuf packet = Unpooled.buffer().writeByte(id).writeByte(1);
                    sender.encode("custom_payload", packet);
                    assertEquals(id <= last ? 3 : 2, packet.readableBytes());
                    assertTrue(peer.writeInbound(packet));
                    ByteBuf decoded = peer.readInbound();
                    try { assertEquals(id, decoded.readUnsignedByte()); }
                    finally { decoded.release(); }
                }
            } finally { peer.finishAndReleaseAll(); }
        }
    }

    @Test void invalidGzipStaysLiteral() throws Exception {
        byte[] raw = new byte[256];
        new Random(22).nextBytes(raw);
        byte[] gzip = gzip(raw, 5);
        for (int damage : new int[]{0, 3, 15, gzip.length - 8, gzip.length - 1}) {
            ByteBuf packet = Unpooled.buffer().writeByte(53).writeZero(11).writeShort(gzip.length).writeBytes(gzip);
            try {
                packet.setByte(14 + damage, gzip[damage] ^ 1);
                byte[] before = ByteBufUtil.getBytes(packet);
                assertFalse(new TileGzip().encode(packet));
                assertArrayEquals(before, ByteBufUtil.getBytes(packet));
            } finally { packet.release(); }
        }
    }

    @Test void rejectUnknownSlotsAndOverlappingSplices() {
        for (int tag : new int[]{LARGE_SEED, LARGE_PATCH, SPLICE, LARGE_SPLICE, TILE}) {
            EmbeddedChannel peer = new EmbeddedChannel(new PlayDecoder(false, TILE));
            try {
                if (tag == SPLICE) {
                    assertTrue(peer.writeInbound(Unpooled.buffer().writeByte(SEED).writeByte(0).writeZero(96)));
                    ((ByteBuf) peer.readInbound()).release();
                }
                ByteBuf packet = Unpooled.buffer().writeByte(tag).writeByte(0).writeByte(60).writeByte(55);
                assertThrows(CorruptedFrameException.class, () -> peer.writeInbound(packet));
                assertFalse(peer.isActive());
            } finally { peer.finishAndReleaseAll(); }
        }
    }
}
