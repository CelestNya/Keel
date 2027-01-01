package dev.keel.mc.mixin;

import dev.keel.mc.config.ConfigPayload;
import dev.keel.mc.config.ConfigServer;
//? if configuration {
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
//?} else {
/*import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;
*///?}
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if configuration && !packettypes {
/*@Mixin(net.minecraft.server.network.ServerCommonPacketListenerImpl.class)
*///?} else {
@Mixin(ServerGamePacketListenerImpl.class)
//?}
abstract class ConfigServerMixin {
    @Inject(method = "handleCustomPayload", at = @At("HEAD"), cancellable = true)
    private void keel$config(ServerboundCustomPayloadPacket packet, CallbackInfo ci) {
        if (!((Object) this instanceof ServerGamePacketListenerImpl game)) return;
        //? if configuration {
        if (packet.payload() instanceof ConfigPayload payload) {
            ConfigServer.receive(game, payload.message());
        //?} else {
        /*if (ConfigPayload.ID.equals(packet.getIdentifier())) {
            ConfigServer.receive(game, dev.keel.netty.ConfigCodec.read(packet.getData()));
        *///?}
            ci.cancel();
        }
    }
}
