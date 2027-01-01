package one.pkg.kfnp.shared.network.pipeline;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageEncoder;

import java.util.List;

/** Test stand-in for the optional FNP encoder. No third-party mod is loaded. */
public final class MinecraftVarintPrepender extends MessageToMessageEncoder<ByteBuf> {
    @Override protected void encode(ChannelHandlerContext ctx, ByteBuf msg, List<Object> out) {
        throw new AssertionError("Unexpected write");
    }
}
