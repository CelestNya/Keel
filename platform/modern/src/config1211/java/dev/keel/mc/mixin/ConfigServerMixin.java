package dev.keel.mc.mixin;

import dev.keel.mc.config.ConfigMessage;
import dev.keel.mc.config.ConfigService;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
abstract class ConfigServerMixin {
    @Inject(method = "handleCustomPayload", at = @At("HEAD"), cancellable = true)
    private void keel$config(ServerboundCustomPayloadPacket packet, CallbackInfo ci) {
        if (packet.payload() instanceof ConfigMessage message) {
            ConfigService.receive((ServerGamePacketListenerImpl) (Object) this, message);
            ci.cancel();
        }
    }
}
