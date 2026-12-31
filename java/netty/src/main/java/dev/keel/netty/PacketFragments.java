package dev.keel.netty;

import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.play.PlayCompression;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.MessageToMessageDecoder;
import io.netty.handler.codec.MessageToMessageEncoder;

import java.util.List;

/** Keep the game's three-byte length field even when zstd replaces per-packet zlib. */
final class PacketFragments extends MessageToMessageDecoder<ByteBuf> {
    private static final int MARKER = 0xfbffffff; // VarInt -5 followed by 0x0f
    private static final int HEADER = 5 + 2 * Integer.BYTES;
    private static final int PART = 1 << 20;
    private static final int MIN = 1 << 21;
    private static final int MAX = 8 << 20;
    private ByteBuf packet;
    private boolean failed;

    static void install(Channel channel, boolean server, String splitter) {
        if (!KeelSession.supports(channel, NativeSession.CAPABILITY_PACKET_FRAGMENTS)) return;
        if (server) {
            channel.pipeline().addAfter("prepender", "keel_fragments", new Encoder(channel));
        } else {
            // Reassemble before play, chunk and traffic records inspect packet IDs.
            channel.pipeline().addAfter(splitter, "keel_fragments", new PacketFragments());
        }
    }

    // An escaped multi-byte ID adds one byte outside the original packet limit.
    // PlayDecoder validates the following ID and strips the escape before dispatch.
    private static boolean validSize(Channel channel, int size, ByteBuf start) {
        if (size >= MIN && size <= MAX) return true;
        return size == MAX + 1 && KeelSession.supports(channel, NativeSession.CAPABILITY_PLAY)
                && start.getUnsignedByte(start.readerIndex()) == PlayCompression.ESCAPE;
    }

    private static final class Encoder extends MessageToMessageEncoder<ByteBuf> {
        private final Channel channel;

        Encoder(Channel channel) { this.channel = channel; }

        @Override public boolean acceptOutboundMessage(Object msg) {
            if (!(msg instanceof ByteBuf)) return false;
            int size = ((ByteBuf) msg).readableBytes();
            // Leave larger, mod-specific framing to the existing pipeline.
            return validSize(channel, size, (ByteBuf) msg);
        }

        @Override protected void encode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
            int size = in.readableBytes();
            for (int offset = 0; offset < size; offset += PART) {
                int length = Math.min(PART, size - offset);
                ByteBuf part = ctx.alloc().buffer(HEADER + length, HEADER + length);
                part.writeInt(MARKER).writeByte(15).writeInt(size).writeInt(offset);
                out.add(part.writeBytes(in, length));
            }
        }
    }

    @Override public boolean acceptInboundMessage(Object msg) {
        if (!(msg instanceof ByteBuf)) return false;
        ByteBuf in = (ByteBuf) msg;
        return failed || packet != null || marked(in);
    }

    private static boolean marked(ByteBuf in) {
        int start = in.readerIndex();
        return in.readableBytes() >= 5 && in.getInt(start) == MARKER && in.getByte(start + 4) == 15;
    }

    @Override protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        if (failed) return;
        if (!marked(in) || in.readableBytes() < HEADER) throw invalid(ctx);
        in.skipBytes(5);
        int size = in.readInt();
        int offset = in.readInt();
        if (packet == null) {
            if (offset != 0 || in.readableBytes() != PART || !validSize(ctx.channel(), size, in)) {
                throw invalid(ctx);
            }
            packet = ctx.alloc().buffer(size, size);
        } else if (offset != packet.writerIndex() || size != packet.capacity()
                || in.readableBytes() != Math.min(PART, packet.writableBytes())) {
            throw invalid(ctx);
        }
        packet.writeBytes(in);
        if (!packet.isWritable()) {
            out.add(packet);
            packet = null;
        }
    }

    private CorruptedFrameException invalid(ChannelHandlerContext ctx) {
        failed = true;
        discard();
        ctx.close();
        return new CorruptedFrameException("Invalid Keel clientbound packet fragment");
    }

    @Override public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        discard();
        super.channelInactive(ctx);
    }

    @Override public void handlerRemoved(ChannelHandlerContext ctx) {
        discard();
    }

    private void discard() {
        if (packet != null) {
            packet.release();
            packet = null;
        }
    }
}
