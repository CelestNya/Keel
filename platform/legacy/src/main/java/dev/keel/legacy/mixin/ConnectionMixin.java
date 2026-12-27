package dev.keel.legacy.mixin;

import dev.keel.legacy.StreamTotals;
import dev.keel.netty.QuicChannel;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.crypto.Cipher;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_2535", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.network.NetworkManager", remap = false)
//?}
abstract class ConnectionMixin {
    @Shadow(aliases = {"field_150746_k", "field_11651"}) private Channel channel;
    @Shadow(aliases = {"field_152463_r", "field_11647"}) private boolean encrypted;

    @Inject(method = "channelActive", at = @At("HEAD"))
    private void keel$measure(ChannelHandlerContext ctx, CallbackInfo ci) {
        StreamTotals.install(ctx);
    }

    @Inject(method = {"func_244777_a", "method_10746"}, at = @At("HEAD"), cancellable = true)
    private void keel$encryptFrames(Cipher decrypt, Cipher encrypt, CallbackInfo ci) {
        if (channel instanceof QuicChannel) {
            ((QuicChannel) channel).enableEncryption(decrypt, encrypt);
            encrypted = true;
            ci.cancel();
        }
    }
}
