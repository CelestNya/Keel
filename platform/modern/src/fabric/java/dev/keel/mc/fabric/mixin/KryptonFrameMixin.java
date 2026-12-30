package dev.keel.mc.fabric.mixin;

import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.KeelSession;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.CompressionDecoder;
import net.minecraft.network.Varint21FrameDecoder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Packet Fixer expands the prepender, but Krypton 0.2.3 overwrites the splitter with a three-byte limit. */
@Mixin(value = Varint21FrameDecoder.class, priority = 1100)
abstract class KryptonFrameMixin {
    @Inject(method = "decode", at = @At("HEAD"), cancellable = true)
    private void keel$largeClientboundFrame(ChannelHandlerContext ctx, ByteBuf in, List<Object> out, CallbackInfo ci) {
        // Keel removes vanilla zlib, so a large sync packet can need a fourth length byte.
        int start = in.readerIndex();
        if (!in.isReadable(4) || (in.getUnsignedMedium(start) & 0x808080) != 0x808080) return;
        if (!ctx.channel().isActive() || !KeelSession.active(ctx.channel())) return;
        var metrics = ConnectionMetrics.of(ctx.channel());
        if (metrics == null || metrics.server()) return;
        var loader = FabricLoader.getInstance();
        if (!loader.isModLoaded("krypton") || !loader.isModLoaded("packetfixer")) return;

        // Keep Minecraft's 8 MiB uncompressed limit. Never allocate based on a partial frame.
        int high = in.getUnsignedByte(start + 3);
        int length = (in.getUnsignedByte(start) & 127) | ((in.getUnsignedByte(start + 1) & 127) << 7)
                | ((in.getUnsignedByte(start + 2) & 127) << 14) | (high << 21);
        if (high == 0 || length > CompressionDecoder.MAXIMUM_UNCOMPRESSED_LENGTH) {
            throw new CorruptedFrameException("Invalid Keel clientbound packet length: " + length);
        }
        ci.cancel();
        if (in.isReadable(4 + length)) {
            in.skipBytes(4);
            out.add(in.readRetainedSlice(length));
        }
    }
}
