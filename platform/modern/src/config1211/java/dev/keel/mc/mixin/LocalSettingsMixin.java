package dev.keel.mc.mixin;

import dev.keel.mc.client.ConfigScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Keep local settings accessible when a server does not advertise the editor. */
@Mixin(ClientPacketListener.class)
abstract class LocalSettingsMixin {
    @Inject(method = "sendCommand", at = @At("HEAD"), cancellable = true)
    private void keel$localSettings(String command, CallbackInfo ci) {
        if (!"keel gui".equals(command)) return;
        var connection = (ClientPacketListener) (Object) this;
        if (connection.getCommands().findNode(List.of("keel", "gui")) != null) return;
        ci.cancel();
        // ChatScreen closes immediately after sending. Open on the next client task.
        var game = Minecraft.getInstance();
        game.tell(() -> {
            if (game.getConnection() == connection && game.screen == null) ConfigScreen.local();
        });
    }
}
