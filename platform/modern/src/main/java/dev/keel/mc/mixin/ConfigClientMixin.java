package dev.keel.mc.mixin;

import dev.keel.mc.client.ConfigScreen;
import dev.keel.mc.config.ConfigPayload;

//? if configuration {
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
//?} else {
/*import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if configuration {
@Mixin(net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl.class)
//?} else {
/*@Mixin(net.minecraft.client.multiplayer.ClientPacketListener.class)
*///?}
abstract class ConfigClientMixin {
    //? if configuration {
    @Inject(method = "handleCustomPayload(Lnet/minecraft/network/protocol/common/ClientboundCustomPayloadPacket;)V",
            at = @At("HEAD"), cancellable = true)
    //?} else {
    /*@Inject(method = "handleCustomPayload", at = @At("HEAD"), cancellable = true)
    *///?}
    private void keel$config(ClientboundCustomPayloadPacket packet, CallbackInfo ci) {
        //? if configuration {
        if (packet.payload() instanceof ConfigPayload payload) {
            ConfigScreen.receive(this, payload.message());
        //?} else {
        /*if (ConfigPayload.ID.equals(packet.getIdentifier())) {
            ConfigScreen.receive(this, dev.keel.netty.ConfigCodec.read(packet.getData()));
        *///?}
            ci.cancel();
        }
    }
}
