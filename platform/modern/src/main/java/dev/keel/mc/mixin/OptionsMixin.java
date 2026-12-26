package dev.keel.mc.mixin;

import dev.keel.mc.client.TrafficOverlay;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;

/** Register before vanilla reads saved bindings, without requiring Fabric API. */
@Mixin(Options.class)
abstract class OptionsMixin {
    @Shadow @Final @Mutable public KeyMapping[] keyMappings;

    @Unique private boolean keel$registered;

    // Forge's Mixin only permits RETURN injections in constructors. Load can run more than once.
    @Inject(method = "load()V", at = @At("HEAD"))
    private void keel$registerTrafficKey(CallbackInfo ci) {
        if (keel$registered) return;
        keel$registered = true;
        keyMappings = Arrays.copyOf(keyMappings, keyMappings.length + 2);
        keyMappings[keyMappings.length - 2] = TrafficOverlay.TOGGLE;
        keyMappings[keyMappings.length - 1] = TrafficOverlay.DIRECT;
    }
}
