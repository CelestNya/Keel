package dev.ascherslink.legacy.hook;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

class FrameHooksTest {
    @Test void plainTcpGetsWidenedPrefixAndKeelKeepsVanillaWidth() throws Exception {
        EmbeddedChannel plain = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        try {
            ChannelHandlerContext ctx = plain.pipeline().firstContext();
            assertNotNull(ctx);
            assertEquals(5, FrameHooks.maxLengthBytes(ctx));
        } finally {
            plain.finish();
        }

        EmbeddedChannel keel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        try {
            activateKeel(keel);
            assertEquals(3, FrameHooks.maxLengthBytes(keel.pipeline().firstContext()),
                    "an active Keel session must keep its 3-byte framing budget");
        } finally {
            keel.finish();
        }
    }

    @Test void frameByteCapIsEightMebibytes() {
        assertDoesNotThrow(() -> FrameHooks.checkInbound(0));
        assertDoesNotThrow(() -> FrameHooks.checkInbound(FrameHooks.MAX_FRAME_BYTES));
        assertDoesNotThrow(() -> FrameHooks.checkOutbound(FrameHooks.MAX_FRAME_BYTES));
        assertThrows(CorruptedFrameException.class, () -> FrameHooks.checkInbound(-1));
        assertThrows(CorruptedFrameException.class, () -> FrameHooks.checkInbound(FrameHooks.MAX_FRAME_BYTES + 1));
        assertThrows(IllegalArgumentException.class, () -> FrameHooks.checkOutbound(-1));
        assertThrows(IllegalArgumentException.class, () -> FrameHooks.checkOutbound(FrameHooks.MAX_FRAME_BYTES + 1));
    }

    @Test void varintPrefixAcceptsVanillaRangeAndRejectsFifthByteOverflow() {
        int[][] valid = {
                {0x7F},
                {0x80, 0x7F},
                {0x80, 0x80, 0x7F},
                {0x80, 0x80, 0x80, 0x7F},
                {0xFF, 0xFF, 0xFF, 0xFF, 0x0F}
        };
        for (int[] bytes : valid) {
            io.netty.buffer.ByteBuf buffer = io.netty.buffer.Unpooled.wrappedBuffer(toBytes(bytes));
            int reader = buffer.readerIndex();
            assertDoesNotThrow(() -> FrameHooks.validateVarintPrefix(buffer));
            assertEquals(reader, buffer.readerIndex(), "validation must never consume bytes");
        }
        for (int fifth : new int[]{0x10, 0x7F}) {
            io.netty.buffer.ByteBuf buffer = io.netty.buffer.Unpooled.wrappedBuffer(
                    new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) fifth});
            assertThrows(CorruptedFrameException.class, () -> FrameHooks.validateVarintPrefix(buffer));
            assertEquals(0, buffer.readerIndex(), "a rejected prefix must not be consumed");
        }
        io.netty.buffer.ByteBuf partial = io.netty.buffer.Unpooled.wrappedBuffer(
                new byte[]{(byte) 0x80, (byte) 0x80});
        assertDoesNotThrow(() -> FrameHooks.validateVarintPrefix(partial));
        assertDoesNotThrow(() -> FrameHooks.validateVarintPrefix(io.netty.buffer.Unpooled.EMPTY_BUFFER));
        assertDoesNotThrow(() -> FrameHooks.validateVarintPrefix(null));
    }

    private static byte[] toBytes(int[] values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) out[i] = (byte) values[i];
        return out;
    }

    private static void activateKeel(Channel channel) throws Exception {
        Class<?> session = Class.forName("dev.keel.netty.KeelSession");
        Method activate = session.getDeclaredMethod("activate", Channel.class, int.class);
        activate.setAccessible(true);
        activate.invoke(null, channel, 0);
    }
}
