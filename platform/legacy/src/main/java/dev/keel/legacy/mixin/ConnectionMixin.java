package dev.keel.legacy.mixin;

import dev.keel.legacy.StreamTotals;
import dev.keel.netty.QuicChannel;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import org.spongepowered.asm.mixin.Dynamic;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import java.security.GeneralSecurityException;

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

    // Krypton 0.1.x skips the vanilla cipher factories. 1.16.5 uses the shared key as the IV.
    @Dynamic("Krypton ClientConnectionEncryptionExtension")
    @Inject(method = "setupEncryption(Ljavax/crypto/SecretKey;)V", at = @At("HEAD"),
            cancellable = true, remap = false, require = 0, expect = 0)
    private void keel$extensionEncryption(SecretKey key, CallbackInfo ci) throws GeneralSecurityException {
        if (!(channel instanceof QuicChannel) || key == null) return;
        QuicChannel quic = (QuicChannel) channel;
        if (!quic.encryptionEnabled()) {
            IvParameterSpec iv = new IvParameterSpec(key.getEncoded());
            Cipher decrypt = Cipher.getInstance("AES/CFB8/NoPadding");
            Cipher encrypt = Cipher.getInstance("AES/CFB8/NoPadding");
            decrypt.init(Cipher.DECRYPT_MODE, key, iv);
            encrypt.init(Cipher.ENCRYPT_MODE, key, iv);
            quic.enableEncryption(decrypt, encrypt);
            encrypted = true;
        }
        ci.cancel();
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
