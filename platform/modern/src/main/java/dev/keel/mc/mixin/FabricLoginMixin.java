package dev.keel.mc.mixin;

import dev.keel.mc.fabric.LoginGate;
import dev.keel.netty.KeelSession;
import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Fabric Networking API moves compression before the vanilla login query site. */
@Pseudo
//? if forge {
/*@Mixin(targets = "net.fabricmc.networking.impl.networking.server.ServerLoginNetworkAddon", remap = false)
*///?} else {
@Mixin(targets = "net.fabricmc.fabric.impl.networking.server.ServerLoginNetworkAddon", remap = false)
//?}
abstract class FabricLoginMixin {
    // Fabric API before the unobfuscated releases uses the name "handler".
    @Shadow(aliases = "handler") @Final private ServerLoginPacketListenerImpl listener;
    @Shadow @Final private Connection connection;

    @Inject(method = "queryTick", at = @At("HEAD"), cancellable = true)
    private void keel$beforeQueries(CallbackInfoReturnable<Boolean> ci) {
        if (!((LoginGate) (Object) listener).keel$loginReady()) ci.setReturnValue(false);
    }

    @Inject(method = "sendCompressionPacket", at = @At("HEAD"), cancellable = true)
    private void keel$skipZlib(CallbackInfo ci) {
        if (KeelSession.active(((ConnectionAccessor) connection).keel$channel())) ci.cancel();
    }
}
