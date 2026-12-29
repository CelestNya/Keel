package dev.keel.mc.mixin;

import dev.keel.core.log.KeelLog;
import dev.keel.mc.chunk.TerrainSource;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Simple Voice Chat advertises its bound socket's port to each joining player. */
@Pseudo
@Mixin(targets = "de.maxhenkel.voicechat.voice.client.ClientManager", remap = false)
abstract class VoiceChatLanMixin {
    // Skip the entire port switch. Cancelling changePort alone would still disconnect the host.
    @Inject(method = "onPublishServer(I)V", at = @At("HEAD"), cancellable = true, require = 0, expect = 0)
    private void keel$keepVoicePort(int requested, CallbackInfo ci) {
        var server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) return;
        var listener = (TerrainSource) server.getConnection();
        if (listener == null) return;
        // Resolve the optional mod's public getters only on publication. Unknown versions
        // should keep their normal behavior even if they move or rename a class.
        try {
            var voicechat = Class.forName("de.maxhenkel.voicechat.Voicechat", false, getClass().getClassLoader());
            var events = voicechat.getField("SERVER").get(null);
            if (events == null) return;
            var voice = events.getClass().getMethod("getServer").invoke(events);
            if (voice == null) return;
            int current = (int) voice.getClass().getMethod("getPort").invoke(voice);
            if (listener.keel$retainVoicePort(requested, current)) {
                KeelLog.info("Keeping Simple Voice Chat on UDP " + current + " because QUIC uses UDP " + requested);
                ci.cancel();
            }
        } catch (ReflectiveOperationException | ClassCastException e) {
            KeelLog.debug("Could not check Simple Voice Chat's LAN port: " + e);
        }
    }
}
