package dev.keel.netty.play;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.MessageToMessageDecoder;

import java.util.List;

import static dev.keel.netty.play.PlayCompression.*;

/** Restore exactly one original packet at a time, before vanilla dispatch. */
final class PlayDecoder extends MessageToMessageDecoder<ByteBuf> {
    private static final int READ_LIMIT = 16 << 20;
    private int remaining = READ_LIMIT;
    private EntityCodec entities;
    private LightCodec lights;
    private boolean failed;

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        if (failed) {
            return;
        }
        int tag = in.isReadable() ? in.getUnsignedByte(in.readerIndex()) : -1;
        if (tag < ENTITY || tag > ESCAPE) {
            out.add(in.retain());
            return;
        }
        in.skipBytes(1);
        ByteBuf packet = null;
        try {
            if (tag == ESCAPE) {
                if (in.readableBytes() < 2 || in.getUnsignedByte(in.readerIndex()) < ENTITY
                        || in.getUnsignedByte(in.readerIndex()) > ESCAPE) {
                    throw new CorruptedFrameException("Invalid escaped packet");
                }
                out.add(in.retain());
                return;
            }
            if (tag == LIGHT) {
                if (lights == null) {
                    lights = new LightCodec();
                }
                packet = lights.decode(in, ctx.alloc(), remaining);
            } else {
                if (entities == null) {
                    entities = new EntityCodec();
                }
                packet = ctx.alloc().buffer(33, 33);
                entities.decode(tag, in, packet);
            }
            remaining -= packet.readableBytes();
            if (remaining < 0 || in.isReadable()) {
                throw new CorruptedFrameException("Excess play data");
            }
            out.add(packet);
            packet = null;
        } catch (RuntimeException failure) {
            failed = true;
            ctx.close();
            if (failure instanceof IndexOutOfBoundsException) {
                throw new CorruptedFrameException("Truncated play record", failure);
            }
            throw failure;
        } finally {
            if (packet != null) {
                packet.release();
            }
        }
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) throws Exception {
        remaining = READ_LIMIT;
        super.channelReadComplete(ctx);
    }
}
