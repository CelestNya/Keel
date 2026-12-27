package dev.keel.netty.chunk;

import dev.keel.core.nativeio.NativeLibrary;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Random;
import java.util.zip.Adler32;

import static org.junit.jupiter.api.Assertions.*;

class AnvilLayersTest {
    @BeforeAll static void load() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
    }

    @Test void malformedBulkAndNoisyInputNeverOverwriteTheOriginal() {
        AnvilLayers codec = new AnvilLayers();
        byte[] noise = new byte[8192];
        new Random(4).nextBytes(noise);
        ByteBuf packet = Unpooled.buffer().writeByte(38).writeShort(1).writeInt(noise.length).writeBoolean(true)
                .writeBytes(noise).writeLong(42).writeShort(1).writeShort(0);
        ByteBuf original = packet.copy();
        try {
            assertNull(codec.pack(packet));
            assertEquals(original, packet);
            packet.setShort(packet.writerIndex() - 4, 255);
            assertNull(codec.pack(packet));
            packet.setShort(packet.writerIndex() - 2, 256);
            assertNull(codec.pack(packet));
            packet.setInt(3, Integer.MAX_VALUE);
            assertNull(codec.pack(packet));
            packet.writerIndex(6);
            assertNull(codec.pack(packet));
        } finally {
            original.release();
            packet.release();
        }
    }

    @Test void validateMaskSizePaletteGridTrailerAndFullConsumption() {
        AnvilLayers codec = new AnvilLayers();
        int size = 8192 + 256;
        Adler32 check = new Adler32();
        check.update(new byte[size]);
        ByteBuf packet = Unpooled.buffer().writeByte(38).writeShort(1).writeInt(size).writeBoolean(false)
                .writeInt(2048).writeInt((int) check.getValue()).writeLong(-1).writeShort(1).writeShort(0)
                .writeShort(256).writeShort(256).writeShort(256).writeZero(256);
        try {
            assertEquals(size, AnvilLayers.rawSize(packet));
            codec.unpack(packet, size).release();
            packet.setInt(3, Integer.MAX_VALUE);
            assertThrows(CorruptedFrameException.class, () -> AnvilLayers.rawSize(packet));
            packet.setInt(3, size).setInt(8, 3);
            assertThrows(CorruptedFrameException.class, () -> AnvilLayers.rawSize(packet));
            packet.setInt(8, 2048).setShort(26, 2);
            assertThrows(CorruptedFrameException.class, () -> codec.unpack(packet, size));
            packet.setShort(26, 0).setByte(28, 17);
            assertThrows(CorruptedFrameException.class, () -> codec.unpack(packet, size));
            packet.setByte(28, 2).setShort(31, 2048);
            assertThrows(CorruptedFrameException.class, () -> codec.unpack(packet, size));
            packet.setShort(31, 4).setInt(33, -1);
            assertThrows(CorruptedFrameException.class, () -> codec.unpack(packet, size));
            packet.writerIndex(28).writeShort(256).writeShort(256).writeShort(256).writeZero(257);
            assertThrows(CorruptedFrameException.class, () -> codec.unpack(packet, size));
            packet.writerIndex(packet.writerIndex() - 1).setInt(12, 7);
            assertThrows(CorruptedFrameException.class, () -> codec.unpack(packet, size));
            packet.writerIndex(25);
            assertThrows(CorruptedFrameException.class, () -> AnvilLayers.rawSize(packet));
        } finally {
            packet.release();
        }
    }

    @Test void growingDictionaryRejectsFutureAndEvictedIdsAtEveryBoundary() {
        ChunkDictionary sender = new ChunkDictionary(false), peer = new ChunkDictionary(false);
        for (int i = 1; i <= ChunkDictionary.SLOTS * 2; ++i) {
            int id = i;
            if ((id & (id - 1)) == 0) {
                assertThrows(CorruptedFrameException.class, () -> peer.resolve(id));
                assertThrows(CorruptedFrameException.class, () -> sender.resolve(Integer.MAX_VALUE));
            }
            byte[] bytes = {(byte) i, (byte) (i >>> 8)};
            assertEquals(0, sender.intern(bytes));
            peer.acceptLiteral(bytes);
            assertEquals(i, sender.lookup(bytes));
            assertSame(bytes, peer.resolve(i));
            if (i > ChunkDictionary.SLOTS) {
                assertThrows(CorruptedFrameException.class, () -> peer.resolve(id - ChunkDictionary.SLOTS));
            }
        }
    }

    @Test void fifoKeepsOnlyLiveIdsAcrossPositiveIntegerWrap() throws Exception {
        ChunkDictionary dictionary = new ChunkDictionary(false);
        // A real wrap happens after all the arrays have already grown.
        for (int i = 0; i < ChunkDictionary.SLOTS; i++) dictionary.acceptLiteral(new byte[1]);
        int first = Integer.MAX_VALUE - ChunkDictionary.SLOTS + 1;
        for (String name : new String[]{"next", "oldest"}) {
            Field field = ChunkDictionary.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setInt(dictionary, name.equals("next") ? first : first - ChunkDictionary.SLOTS);
        }
        for (int i = 0; i < ChunkDictionary.SLOTS; ++i) {
            byte[] bytes = {(byte) i, (byte) (i >>> 8)};
            dictionary.intern(bytes);
            assertSame(bytes, dictionary.resolve(first + i));
        }
        assertThrows(CorruptedFrameException.class, () -> dictionary.resolve(1));
        byte[] wrapped = {1, 2, 3};
        dictionary.intern(wrapped);
        assertEquals(1, dictionary.lookup(wrapped));
        assertSame(wrapped, dictionary.resolve(1));
        assertThrows(CorruptedFrameException.class, () -> dictionary.resolve(first));
        assertThrows(CorruptedFrameException.class, () -> dictionary.resolve(first + 1));
        assertThrows(CorruptedFrameException.class, () -> dictionary.resolve(0));
        assertThrows(CorruptedFrameException.class, () -> dictionary.resolve(-1));
        assertEquals(2, dictionary.resolve(Integer.MAX_VALUE).length);
    }
}
