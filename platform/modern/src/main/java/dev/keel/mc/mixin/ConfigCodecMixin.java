package dev.keel.mc.mixin;

import dev.keel.mc.config.ConfigPayload;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.ArrayList;
import java.util.List;

/** Register on the play codecs without depending on Fabric API. NeoForge has its own registrar. */
@Mixin({ClientboundCustomPayloadPacket.class, ServerboundCustomPayloadPacket.class})
abstract class ConfigCodecMixin {
    //? if packettypes {
    @ModifyArg(method = "<clinit>", index = 1, at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;codec("
                    + "Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$FallbackProvider;"
                    + "Ljava/util/List;)Lnet/minecraft/network/codec/StreamCodec;"))
    private static List<CustomPacketPayload.TypeAndCodec<?, ?>> keel$configCodec(
            List<CustomPacketPayload.TypeAndCodec<?, ?>> original) {
        var entries = new ArrayList<>(original);
        entries.add(new CustomPacketPayload.TypeAndCodec<>(ConfigPayload.TYPE, ConfigPayload.CODEC));
        return entries;
    }
    //?} else {
    /*@org.spongepowered.asm.mixin.injection.Inject(method = "readPayload", at = @At("HEAD"), cancellable = true)
    private static void keel$read(net.minecraft.resources.ResourceLocation id, net.minecraft.network.FriendlyByteBuf buf,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<CustomPacketPayload> cir) {
        if (ConfigPayload.ID.equals(id)) cir.setReturnValue(new ConfigPayload(dev.keel.netty.ConfigCodec.read(buf)));
    }
    *///?}
}
