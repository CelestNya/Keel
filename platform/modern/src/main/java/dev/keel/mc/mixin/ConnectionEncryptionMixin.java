package dev.keel.mc.mixin;

import dev.keel.netty.QuicChannel;
import io.netty.channel.Channel;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.crypto.Cipher;

/** Keep the vanilla login ciphers, but apply them to compressed Keel frames. */
@Mixin(Connection.class)
abstract class ConnectionEncryptionMixin {
    @Shadow private Channel channel;
    //? if <26.2 {
    @Shadow private boolean encrypted;
    //?}

    //? if loginoptions {
    /*// The client enables the two directions on opposite sides of its options acknowledgement.
    @Inject(method = "setInboundEncryptionKey", at = @At("HEAD"), cancellable = true)
    private void keel$decryptFrames(Cipher decrypt, CallbackInfo ci) {
        if (channel instanceof QuicChannel quic) {
            quic.enableInboundEncryption(decrypt);
            ci.cancel();
        }
    }

    @Inject(method = "setOutboundEncryptionKey", at = @At("HEAD"), cancellable = true)
    private void keel$encryptFrames(Cipher encrypt, CallbackInfo ci) {
        if (channel instanceof QuicChannel quic) {
            quic.enableOutboundEncryption(encrypt);
            ci.cancel();
        }
    }
    *///?} else {
    @Inject(method = "setEncryptionKey", at = @At("HEAD"), cancellable = true)
    private void keel$encryptFrames(Cipher decrypt, Cipher encrypt, CallbackInfo ci) {
        if (channel instanceof QuicChannel quic) {
            quic.enableEncryption(decrypt, encrypt);
            //? if <26.2 {
            encrypted = true;
            //?}
            ci.cancel();
        }
    }
    //?}
}
