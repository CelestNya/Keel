package dev.keel.mc.mixin;

import dev.keel.netty.KryptonFrames;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Varint21FrameDecoder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Queue our HEAD callback before Reno's priority-1000 callback, which always cancels decode. */
@Mixin(value = Varint21FrameDecoder.class, priority = 900)
abstract class KryptonFrameMixin {
    @Inject(method = "decode", at = @At("HEAD"), cancellable = true)
    private void keel$largeClientboundFrame(ChannelHandlerContext ctx, ByteBuf in, List<Object> out, CallbackInfo ci) {
        if (KryptonFrames.tryDecode(ctx.channel(), in, out, KryptonFrameMixin::keel$loaded)) ci.cancel();
    }

    @Unique
    private static boolean keel$loaded(String id) {
        //? if fabric {
        return net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded(id);
        //?} else if neofml && >=1.20.4 {
        /*return net.neoforged.fml.ModList.get().isLoaded(id);
        *///?} else if neofml {
        /*return net.neoforged.fml.loading.LoadingModList.get().getModFileById(id) != null;
        *///?} else if >=26.1 {
        /*return net.minecraftforge.fml.loading.LoadingModList.getModFileById(id) != null;
        *///?} else {
        /*return net.minecraftforge.fml.loading.LoadingModList.get().getModFileById(id) != null;
        *///?}
    }
}
