package dev.keel.netty.benchmark;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.MessageToMessageDecoder;

import java.util.List;
import java.util.zip.Inflater;

/** TCP byte counters and the vanilla 256-byte compression threshold for the offline probe. */
final class VanillaProbeCodec extends ChannelDuplexHandler {
    private long received;
    private long sent;
    private boolean compressed;

    long received() {
        return received;
    }

    long sent() {
        return sent;
    }

    @Override public void channelRead(ChannelHandlerContext ctx, Object msg) {
        received += ((ByteBuf) msg).readableBytes();
        ctx.fireChannelRead(msg);
    }

    @Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
        sent += ((ByteBuf) msg).readableBytes();
        ctx.write(msg, promise);
    }

    boolean compressed() {
        return compressed;
    }

    void enable(ChannelHandlerContext ctx, ByteBuf settings) {
        if (compressed || settings.readableBytes() != 2 || settings.readUnsignedShort() != 0x8002) {
            throw new IllegalStateException("Expected vanilla compression threshold 256");
        }
        compressed = true;
        ctx.pipeline().addAfter("splitter", "inflate", new Inflate());
    }

    private static final class Inflate extends MessageToMessageDecoder<ByteBuf> {
        @Override protected void decode(ChannelHandlerContext ctx, ByteBuf packet, List<Object> out) throws Exception {
            int length = length(packet);
            if (length == 0) {
                out.add(packet.retain());
                return;
            }
            if (length < 256 || length > 8 << 20) {
                throw new CorruptedFrameException("Invalid vanilla packet length");
            }
            byte[] source = new byte[packet.readableBytes()];
            packet.readBytes(source);
            byte[] decoded = new byte[length];
            Inflater inflater = new Inflater();
            try {
                inflater.setInput(source);
                if (inflater.inflate(decoded) != length || !inflater.finished() || inflater.getRemaining() != 0) {
                    throw new CorruptedFrameException("Incomplete or trailing zlib data");
                }
                out.add(Unpooled.wrappedBuffer(decoded));
            } finally {
                inflater.end();
            }
        }

        private static int length(ByteBuf packet) {
            int value = 0;
            for (int shift = 0; shift < 28; shift += 7) {
                int next = packet.readUnsignedByte();
                value |= (next & 127) << shift;
                if (next < 128) {
                    return value;
                }
            }
            throw new CorruptedFrameException("Oversized length VarInt");
        }
    }
}
