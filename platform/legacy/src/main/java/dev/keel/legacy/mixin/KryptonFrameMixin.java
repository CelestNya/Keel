package dev.keel.legacy.mixin;

import dev.keel.netty.KryptonFrames;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_2550", priority = 900, remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.network.NettyVarint21FrameDecoder", priority = 900, remap = false)
//?}
abstract class KryptonFrameMixin {
    @Inject(method = "decode", at = @At("HEAD"), cancellable = true)
    private void keel$largeClientboundFrame(ChannelHandlerContext ctx, ByteBuf in, List<Object> out, CallbackInfo ci) {
        if (KryptonFrames.tryDecode(ctx.channel(), in, out, KryptonFrameMixin::keel$loaded)) ci.cancel();
    }

    @Unique
    private static boolean keel$loaded(String id) {
        //? if fabric {
        /*return net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded(id);
        *///?} else {
        return net.minecraftforge.fml.ModList.get().isLoaded(id);
        //?}
    }
}
