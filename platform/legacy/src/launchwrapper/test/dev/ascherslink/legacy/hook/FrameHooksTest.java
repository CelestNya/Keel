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

    private static void activateKeel(Channel channel) throws Exception {
        Class<?> session = Class.forName("dev.keel.netty.KeelSession");
        Method activate = session.getDeclaredMethod("activate", Channel.class, int.class);
        activate.setAccessible(true);
        activate.invoke(null, channel, 0);
    }
}
