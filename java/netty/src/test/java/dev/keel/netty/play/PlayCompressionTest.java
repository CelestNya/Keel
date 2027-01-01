package dev.keel.netty.play;

import dev.keel.netty.VarInts;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class PlayCompressionTest {
    private final PlayCompression sender = new PlayCompression();
    private final EmbeddedChannel client = new EmbeddedChannel(new PlayDecoder());

    @AfterEach
    void close() {
        client.finishAndReleaseAll();
    }

    private int exchange(String name, ByteBuf packet) {
        byte[] original = ByteBufUtil.getBytes(packet);
        int start = packet.readerIndex();
        sender.encode(name, packet);
        int encoded = packet.readableBytes();
        assertEquals(start, packet.readerIndex());
        assertTrue(client.writeInbound(packet));
        ByteBuf restored = client.readInbound();
        try {
            assertArrayEquals(original, ByteBufUtil.getBytes(restored));
            assertNull(client.readInbound());
        } finally {
            restored.release();
        }
        return encoded;
    }

    private static ByteBuf entity(int packetId, int id) {
        ByteBuf packet = Unpooled.directBuffer().writeShort(42).skipBytes(2).writeByte(packetId);
        VarInts.write(packet, id);
        return packet;
    }

    @Test
    void protocol754LightDeltasWorkWithoutTerrainCaching() {
        PlayCompression source = new PlayCompression(false, true);
        EmbeddedChannel destination = new EmbeddedChannel(new PlayDecoder(false, true));
        try {
            for (int pass = 0; pass < 3; pass++) {
                ByteBuf data = Unpooled.buffer().writeByte(35);
                VarInts.write(data, -31);
                VarInts.write(data, 62);
                data.writeBoolean(true).writeByte(1).writeByte(4).writeShort(0);
                data.writeShort(0x8010).writeZero(2048).writeShort(0x8010).writeZero(2047).writeByte(pass);
                byte[] expected = ByteBufUtil.getBytes(data);
                source.encode("light_update", data);
                if (pass > 0) assertTrue(data.readableBytes() < 90);
                assertTrue(destination.writeInbound(data));
                ByteBuf result = destination.readInbound();
                try { assertArrayEquals(expected, ByteBufUtil.getBytes(result)); }
                finally { result.release(); }
            }
        } finally { destination.finishAndReleaseAll(); }
    }

    @Test
    void fixedWidthEntityUpdatesPreserveAllFieldsAndCollisions() {
        EntityCodec encoder = new EntityCodec(true), decoder = new EntityCodec(true);
        Random random = new Random(104);
        int[] lengths = {3, 5, 2, 6, 1, 14};
        ByteBuf packet = Unpooled.buffer(), restored = Unpooled.buffer();
        try {
            for (int pass = 0; pass < 2000; pass++) {
                int type = random.nextInt(lengths.length);
                byte[] fields = new byte[lengths[type]];
                random.nextBytes(fields);
                packet.clear().writeByte(type + 20).writeInt((pass % 7) * 256 + (pass % 3)).writeBytes(fields);
                byte[] original = ByteBufUtil.getBytes(packet);
                encoder.encode(EntityCodec.Kind.values()[type], packet);
                decoder.decode(packet.readUnsignedByte(), packet, restored.clear());
                assertFalse(packet.isReadable());
                assertArrayEquals(original, ByteBufUtil.getBytes(restored));
            }
        } finally {
            packet.release();
            restored.release();
        }
    }

    @Test
    void preservesEveryUpdateAcrossSlotCollisionsAndPacketIdChanges() {
        String[] names = {"move_entity_pos", "move_entity_pos_rot", "move_entity_rot",
                "set_entity_motion", "rotate_head", "teleport_entity"};
        int[] lengths = {7, 9, 3, 6, 1, 27};
        int[] ids = {0, 1, 127, 128, 257, 16384, Integer.MAX_VALUE};
        Random random = new Random(2026);
        for (int i = 0; i < 12000; i++) {
            int kind = random.nextInt(names.length);
            int id = ids[random.nextInt(ids.length)];
            ByteBuf packet = entity(kind + (i < 6000 ? 10 : 20), id);
            byte[] fields = new byte[lengths[kind]];
            random.nextBytes(fields);
            if (kind != 3 && kind != 4) {
                fields[fields.length - 1] &= 1;
            }
            exchange(names[kind], packet.writeBytes(fields));
        }
    }

    @Test
    void predictsRepeatedVectorsSuccessorsAndHeadYawWithoutWaitingForFlush() {
        for (int pass = 0; pass < 3; pass++) {
            for (int id = 128; id < 142; id++) {
                ByteBuf update = entity(47, id).writeShort(123).writeShort(-2048).writeShort(32767)
                        .writeByte(127 + pass).writeByte(0).writeBoolean(true);
                int position = exchange("move_entity_pos_rot", update);
                int head = exchange("rotate_head", entity(72, id).writeByte(127 + pass));
                if (pass == 2) {
                    assertEquals(2, position);
                    assertEquals(1, head);
                }
            }
        }
    }

    @Test
    void preservesSignedWraparoundAndRawFloatingPointBits() {
        for (int value : new int[]{0, -1, 128, 127, -128, -129, 2047, -2048, 2048, 32767, -32768, 0}) {
            exchange("set_entity_motion", entity(90, 7).writeShort(value).writeShort(-value).writeShort(0));
            exchange("teleport_entity", entity(112, 7).writeLong(0x7ff8_0000_0000_0001L)
                    .writeLong(Long.MIN_VALUE).writeLong(value).writeByte(value).writeByte(0).writeByte(1));
        }
    }

    @Test
    void preservesMultiBytePacketIdsAndUnknownLayouts() {
        for (int id = 128; id <= 255; id++) {
            exchange("mod:example", Unpooled.buffer().writeByte(id).writeByte(1).writeInt(-1));
        }
        assertEquals(4, exchange("rotate_head", Unpooled.buffer().writeInt(0x48800000)));
        assertEquals(9, exchange("move_entity_pos", entity(46, 2).writeZero(6).writeByte(2)));
        assertEquals(5, exchange("chunk", Unpooled.buffer().writeInt(-1).writeByte(15)));
    }

    private static ByteBuf light(int x, byte[] sky, byte[] block) {
        ByteBuf packet = Unpooled.directBuffer().writeInt(77).skipBytes(4).writeByte(42);
        VarInts.write(packet, x);
        VarInts.write(packet, -17);
        // Section 65 of both light types, with unrelated empty masks.
        packet.writeByte(2).writeLong(0).writeLong(2).writeByte(2).writeLong(0).writeLong(2);
        packet.writeByte(0).writeByte(1).writeLong(1);
        packet.writeByte(1).writeShort(0x8010).writeBytes(sky);
        return packet.writeByte(1).writeShort(0x8010).writeBytes(block);
    }

    @Test
    void sendsOnlyChangedLightWordsAndFallsBackOnDenseChanges() {
        byte[] sky = new byte[2048];
        byte[] block = new byte[2048];
        Random random = new Random(981);
        random.nextBytes(sky);
        assertTrue(exchange("light_update", light(-1, sky, block)) >= 4096);
        int repeated = exchange("light_update", light(-1, sky, block));
        assertTrue(repeated < 80);
        sky[0]++;
        sky[2047]++;
        block[63]++;
        assertEquals(repeated + 2 * 32 + 3 * 8, exchange("light_update", light(-1, sky, block)));
        random.nextBytes(block);
        assertEquals(repeated + 2048, exchange("light_update", light(-1, sky, block)));
        assertEquals(repeated, exchange("light_update", light(-1, sky, block)));
    }

    @Test
    void skipsUnrecognizedLightLayoutsAndEvictsBothSidesInTheSameOrder() {
        byte[] data = new byte[2048];
        for (int i = 0; i < 128; i++) {
            exchange("light_update", light(i, data, data));
        }
        ByteBuf malformed = light(0, data, data).writeByte(0);
        assertEquals(malformed.readableBytes(), exchange("light_update", malformed));
        exchange("light_update", light(128, data, data));
        assertTrue(exchange("light_update", light(0, data, data)) >= 4096);
    }

    @Test
    void rejectsMissingLightHistory() {
        byte[] data = new byte[2048];
        ByteBuf first = light(4, data, data);
        sender.encode("light_update", first);
        first.release();
        ByteBuf repeat = light(4, data, data);
        sender.encode("light_update", repeat);
        reject(repeat);
    }

    @Test
    void rejectsCorruptLightLiteral() {
        ByteBuf packet = light(1, new byte[2048], new byte[2048]);
        sender.encode("light_update", packet);
        reject(packet.setByte(packet.writerIndex() - 1, 1));
    }

    @Test
    void rejectsTruncatedEntityLiteral() {
        reject(Unpooled.buffer().writeByte(0x8c).writeByte(46).writeByte(128));
    }

    @Test
    void rejectsUnknownEntityReferences() {
        reject(Unpooled.buffer().writeByte(0x88).writeByte(5));
    }

    @Test
    void rejectsNonzeroVectorPadding() {
        reject(Unpooled.buffer().writeByte(0x8c).writeByte(46).writeByte(1).writeByte(2).writeShort(0x00f0));
    }

    @Test
    void rejectsTrailingEntityBytes() {
        reject(Unpooled.buffer().writeByte(0xcc).writeByte(72).writeByte(4).writeShort(0));
    }

    @Test
    void enforcesTheLightExpansionBudgetAcrossOneRead() {
        byte[] data = new byte[2048];
        exchange("light_update", light(1, data, data));
        ByteBuf packet = light(1, data, data);
        int size = packet.readableBytes();
        sender.encode("light_update", packet);
        try {
            for (int i = 0; i < (16 << 20) / size; i++) {
                client.pipeline().fireChannelRead(packet.retainedDuplicate());
                ByteBuf restored = client.readInbound();
                assertEquals(size, restored.readableBytes());
                restored.release();
            }
            reject(packet.retainedDuplicate());
        } finally {
            packet.release();
        }
    }

    private void reject(ByteBuf record) {
        assertThrows(CorruptedFrameException.class, () -> client.writeInbound(record));
        assertFalse(client.isOpen());
        assertNull(client.readInbound());
    }
}
