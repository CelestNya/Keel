package dev.keel.netty.play;

import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.VarInts;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class PayloadIndexTest {
    @Test
    void diversePayloadsSaveStreamBytesButRegularSequencesStayVanilla() throws Exception {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
        int baseline = replay(false, true);
        assertTrue(replay(true, true) < baseline);
        assertEquals(replay(false, false), replay(true, false));
    }

    private int replay(boolean enabled, boolean shuffled) throws Exception {
        PlayCompression sender = new PlayCompression(enabled);
        EmbeddedChannel client = new EmbeddedChannel(new PlayDecoder(enabled));
        Random random = new Random(91);
        ByteBuf batch = Unpooled.directBuffer();
        try (NativeSession session = NativeSession.client(1, 3, 22, 24)) {
            for (int i = 0; i < 4096; i++) {
                int id = shuffled ? random.nextInt(16) : i % 16;
                byte[] name = ("factory:machine_update_" + id).getBytes(StandardCharsets.US_ASCII);
                ByteBuf packet = Unpooled.directBuffer().writeShort(123).skipBytes(2);
                packet.writeByte(21).writeByte(name.length).writeBytes(name).writeInt(random.nextInt());
                byte[] original = ByteBufUtil.getBytes(packet);
                sender.encode("custom_payload", packet);
                assertEquals(2, packet.readerIndex());
                assertEquals(123, packet.getShort(0));
                if (!shuffled || !enabled) assertArrayEquals(original, ByteBufUtil.getBytes(packet));
                VarInts.write(batch, packet.readableBytes());
                batch.writeBytes(packet, packet.readerIndex(), packet.readableBytes());
                assertTrue(client.writeInbound(packet));
                ByteBuf decoded = client.readInbound();
                try {
                    assertArrayEquals(original, ByteBufUtil.getBytes(decoded));
                } finally {
                    decoded.release();
                }
                if (i % 16 == 15) {
                    session.write(batch.nioBuffer(), 0, batch.readableBytes());
                    batch.clear();
                }
            }
            return session.pendingWire();
        } finally {
            batch.release();
            client.finishAndReleaseAll();
        }
    }

    @Test
    void escapesOnlyNegotiatedTagsAndLeavesLargePayloadsAlone() {
        for (boolean enabled : new boolean[]{false, true}) {
            PlayCompression sender = new PlayCompression(enabled);
            EmbeddedChannel client = new EmbeddedChannel(new PlayDecoder(enabled));
            try {
                for (int tag : new int[]{PlayCompression.DEFINE, PlayCompression.PAYLOAD}) {
                    ByteBuf packet = Unpooled.buffer().writeByte(tag).writeByte(1).writeByte(9);
                    sender.encode("custom_payload", packet);
                    assertEquals(enabled ? 4 : 3, packet.readableBytes());
                    assertTrue(client.writeInbound(packet));
                    ByteBuf decoded = client.readInbound();
                    assertEquals(tag, decoded.readUnsignedByte());
                    assertEquals(2, decoded.readableBytes());
                    decoded.release();
                }
            } finally {
                client.finishAndReleaseAll();
            }
        }
        ByteBuf large = Unpooled.buffer().writeByte(21).writeByte(8).writeZero(8 + 65);
        assertEquals(0, PayloadIndex.prefixLength(large));
        large.release();
    }

    @Test
    void rejectsMissingDuplicateAndOversizeReferences() {
        for (int mode = 0; mode < 3; mode++) {
            EmbeddedChannel client = new EmbeddedChannel(new PlayDecoder(true));
            try {
                if (mode != 0) {
                    assertTrue(client.writeInbound(definition()));
                    client.<ByteBuf>readInbound().release();
                }
                ByteBuf record = mode == 1 ? definition() : Unpooled.buffer()
                        .writeByte(PlayCompression.PAYLOAD).writeByte(255).writeZero(mode == 0 ? 0 : 65);
                assertThrows(CorruptedFrameException.class, () -> client.writeInbound(record));
                assertFalse(client.isOpen());
            } finally {
                client.finishAndReleaseAll();
            }
        }
    }

    private ByteBuf definition() {
        return Unpooled.buffer().writeByte(PlayCompression.DEFINE).writeByte(255)
                .writeByte(21).writeByte(8).writeZero(8);
    }
}
