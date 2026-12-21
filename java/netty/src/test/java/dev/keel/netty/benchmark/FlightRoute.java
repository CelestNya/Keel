package dev.keel.netty.benchmark;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;

import java.util.concurrent.TimeUnit;

/** One level out-and-back pass on a prepared, obstacle-free creative test world. */
final class FlightRoute {
    private static final int LEG_STEPS = 80;
    private double x;
    private double y;
    private double z;
    private int step;

    void position(ByteBuf packet) {
        int start = packet.readerIndex();
        x = packet.getDouble(start);
        y = packet.getDouble(start + 8);
        z = packet.getDouble(start + 16);
    }

    void writePosition(ByteBuf packet) {
        packet.writeDouble(x).writeDouble(y).writeDouble(z).writeFloat(0).writeFloat(0).writeBoolean(false);
    }

    void start(ChannelHandlerContext ctx, Runnable send, Runnable complete) {
        ctx.executor().schedule(() -> move(ctx, send, complete), 500, TimeUnit.MILLISECONDS);
    }

    private void move(ChannelHandlerContext ctx, Runnable send, Runnable complete) {
        if (!ctx.channel().isActive()) {
            return;
        }
        try {
            if (step == LEG_STEPS * 2) {
                complete.run();
                return;
            }
            x += step < LEG_STEPS ? 2 : -2;
            send.run();
            step++;
            int delay = step % LEG_STEPS == 0 ? 1500 : 50;
            ctx.executor().schedule(() -> move(ctx, send, complete), delay, TimeUnit.MILLISECONDS);
        } catch (RuntimeException failure) {
            ctx.pipeline().fireExceptionCaught(failure);
        }
    }
}
