package dev.keel.mc.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.keel.netty.QuicChannel;
import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Suppress the vanilla compression packet and its zlib setup callback together. */
@Mixin(ServerLoginPacketListenerImpl.class)
abstract class ServerLoginMixin {
    @Shadow @Final Connection connection;

    @ModifyExpressionValue(method = "verifyLoginAndFinishConnectionSetup", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;getCompressionThreshold()I", ordinal = 0))
    private int keel$compressionThreshold(int threshold) {
        return ((ConnectionAccessor) connection).keel$channel() instanceof QuicChannel ? -1 : threshold;
    }
}
