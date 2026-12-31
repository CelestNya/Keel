package dev.ascherslink.legacy.hook;

import dev.keel.netty.KeelSession;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;

/**
 * Length-prefix policy for Minecraft's vanilla packet framing (MessageSerializer2/MessageDeserializer2).
 *
 * Vanilla 1.7.10 accepts at most a 3-byte VarInt prefix (about 2 MiB). Plain TCP connections outside
 * a Keel session keep the NetFix compatibility win: up to 5 prefix bytes and 8 MiB per frame. Once a
 * Keel session (QUIC or Forge TCP Zstd) is active its own framing owns the stream, so these classes
 * keep the original 3-byte budget if a frame still passes through them.
 */
public final class FrameHooks {
    /** Hard cap for a single frame on both directions, matching the Keel frame limit. */
    public static final int MAX_FRAME_BYTES = 8 << 20;
    private static final int VANILLA_PREFIX_BYTES = 3;
    private static final int EXTENDED_PREFIX_BYTES = 5;

    private FrameHooks() {}

    /** Maximum VarInt bytes allowed for the length prefix of the connection behind {@code ctx}. */
    public static int maxLengthBytes(ChannelHandlerContext ctx) {
        try {
            return isKeel(ctx == null ? null : ctx.channel()) ? VANILLA_PREFIX_BYTES : EXTENDED_PREFIX_BYTES;
        } catch (Throwable failure) {
            return VANILLA_PREFIX_BYTES;
        }
    }

    private static boolean isKeel(Channel channel) {
        return channel != null && KeelSession.active(channel);
    }

    /** Called after the receiver has parsed the declared frame length. */
    public static void checkInbound(int length) {
        if (length < 0 || length > MAX_FRAME_BYTES) {
            throw new CorruptedFrameException("Invalid packet length: " + length);
        }
    }

    /** Called after the sender has measured the frame payload. */
    public static void checkOutbound(int length) {
        if (length < 0 || length > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException("Packet length " + length + " exceeds " + MAX_FRAME_BYTES + " bytes");
        }
    }
}
