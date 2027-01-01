package dev.keel.netty;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.MessageToMessageEncoder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class KryptonFramesTest {
    private final EmbeddedChannel channel = new EmbeddedChannel();
    private final ByteBuf in = Unpooled.buffer();
    private final List<Object> out = new ArrayList<>();
    private final Predicate<String> both = Arrays.asList("krypton", "packetfixer")::contains;

    @AfterEach void close() {
        for (Object frame : out) ((ByteBuf) frame).release();
        in.release();
        channel.finishAndReleaseAll();
    }

    @Test void fragmentedLengthAndPayloadLeaveTheFollowingPacketIntact() {
        ConnectionMetrics.install(channel, false);
        KeelSession.activate(channel, 0);
        for (int length : new int[]{1 << 21, 3_000_000, 8 << 20}) {
            in.clear().writeByte(0).skipBytes(1);
            for (int i = 0; i < 3; i++) {
                in.writeByte((length >>> (7 * i) & 127) | 128);
                assertEquals(i == 2, KryptonFrames.tryDecode(channel, in, out, both));
                assertEquals(1, in.readerIndex());
            }
            in.writeByte(length >>> 21).writeByte(42).writeZero(length - 2);
            assertTrue(KryptonFrames.tryDecode(channel, in, out, both));
            assertEquals(1, in.readerIndex());
            assertTrue(out.isEmpty());
            in.writeByte(43).writeByte(1).writeByte(44);
            assertTrue(KryptonFrames.tryDecode(channel, in, out, both));
            assertEquals(1, out.size());
            ByteBuf frame = (ByteBuf) out.remove(0);
            try {
                assertEquals(length, frame.readableBytes());
                assertEquals(42, frame.getByte(0));
                assertEquals(43, frame.getByte(length - 1));
            } finally {
                frame.release();
            }
            assertEquals(2, in.readableBytes());
            assertEquals(0x012c, in.readUnsignedShort());
        }
    }

    @Test void rejectsNonCanonicalOversizedAndUnterminatedLengthsBeforeAllocation() {
        ConnectionMetrics.install(channel, false);
        KeelSession.activate(channel, 0);
        for (int header : new int[]{0x80808000, 0x81808004, 0x80808080}) {
            in.clear().writeInt(header);
            assertThrows(CorruptedFrameException.class, () -> KryptonFrames.tryDecode(channel, in, out, both));
            assertEquals(0, in.readerIndex());
            assertTrue(out.isEmpty());
        }
    }

    @Test void onlyAffectedSplittersWithExtendedWritersAreHandled() {
        ConnectionMetrics.install(channel, false);
        in.writeInt(0x80808001);
        assertFalse(KryptonFrames.tryDecode(channel, in, out, both));
        KeelSession.activate(channel, 0);
        assertFalse(KryptonFrames.tryDecode(channel, in, out, "packetfixer"::equals));
        for (String mod : new String[]{"krypton", "kreno", "krypton_fnp", "pluto"}) {
            assertFalse(KryptonFrames.tryDecode(channel, in, out, mod::equals));
            assertTrue(KryptonFrames.tryDecode(channel, in, out, Arrays.asList(mod, "packetfixer")::contains));
        }
        channel.pipeline().addLast("prepender", new MinecraftVarintPrepender());
        assertFalse(KryptonFrames.tryDecode(channel, in, out, "krypton_fnp"::equals));
        channel.pipeline().replace("prepender", "prepender", new one.pkg.kfnp.shared.network.pipeline.MinecraftVarintPrepender());
        assertTrue(KryptonFrames.tryDecode(channel, in, out, "krypton_fnp"::equals));
        assertFalse(KryptonFrames.tryDecode(channel, in, out, id -> false));
        in.clear().writeInt(0xffff7f00);
        assertFalse(KryptonFrames.tryDecode(channel, in, out, both));
        assertEquals(0, in.readerIndex());
    }

    @Test void integratedServerKeepsItsOwnLengthChecks() {
        ConnectionMetrics.install(channel, true);
        KeelSession.activate(channel, 0);
        in.writeInt(0x80808001);
        assertFalse(KryptonFrames.tryDecode(channel, in, out, both));
        assertEquals(0, in.readerIndex());
    }

    // A different mod may install an encoder with the same simple name.
    private static final class MinecraftVarintPrepender extends MessageToMessageEncoder<ByteBuf> {
        @Override protected void encode(ChannelHandlerContext ctx, ByteBuf msg, List<Object> out) {
            throw new AssertionError("Unexpected write");
        }
    }
}
