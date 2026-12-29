package dev.keel.mc.mixin;

import dev.keel.netty.QuicChannel;
import io.netty.channel.Channel;
import net.minecraft.network.Connection;
//? if forge && =1.19.2 {
/*import net.minecraft.util.Crypt;
import net.minecraft.util.CryptException;
import org.spongepowered.asm.mixin.Dynamic;
import javax.crypto.SecretKey;
*///?}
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

    //? if forge && =1.19.2 {
    /*// Pluto redirects both server cipher factories to this method and skips setEncryptionKey.
    // Keep TCP on Pluto's pipeline. QUIC needs the same outer cipher as the vanilla client.
    @Dynamic("Pluto's ClientConnectionEncryptionExtension")
    @Inject(method = "setupEncryption(Ljavax/crypto/SecretKey;)V", at = @At("HEAD"),
            cancellable = true, remap = false, require = 0, expect = 0)
    private void keel$plutoEncryption(SecretKey key, CallbackInfo ci) throws CryptException {
        if (channel instanceof QuicChannel) {
            if (!encrypted) {
                ((Connection) (Object) this).setEncryptionKey(Crypt.getCipher(Cipher.DECRYPT_MODE, key),
                        Crypt.getCipher(Cipher.ENCRYPT_MODE, key));
                var metrics = dev.keel.netty.ConnectionMetrics.of(channel);
                if (metrics != null) metrics.markPlutoEncryption();
            }
            ci.cancel();
        }
    }

    *///?}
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
