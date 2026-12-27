package dev.keel.legacy.mixin;

import dev.keel.legacy.LegacyTraffic;
import dev.keel.netty.ServerTraffic;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_3324", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.server.management.PlayerList", remap = false)
//?}
abstract class PlayerListMixin implements ServerTraffic.Source {
    @Unique private final LegacyTraffic keel$traffic = new LegacyTraffic();

    @Inject(method = {"func_72355_a", "method_14570"}, at = @At("HEAD"))
    private void keel$join(@Coerce Object manager, @Coerce Object player, CallbackInfo ci) {
        keel$traffic.joined(manager, player);
    }

    @Inject(method = {"func_72374_b", "method_14601"}, at = @At("TAIL"))
    private void keel$sample(CallbackInfo ci) {
        keel$traffic.tick(this);
    }

    @Override public ServerTraffic.Snapshot keel$hostTraffic() {
        return keel$traffic.snapshot();
    }
}
