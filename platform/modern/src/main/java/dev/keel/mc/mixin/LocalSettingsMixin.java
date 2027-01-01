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
//? if <=1.19 {
/*@Mixin(net.minecraft.client.player.LocalPlayer.class)
*///?} else if <1.19.3 {
/*@Mixin(net.minecraft.client.gui.screens.ChatScreen.class)
*///?} else {
@Mixin(ClientPacketListener.class)
//?}
abstract class LocalSettingsMixin {
    //? if <=1.19 {
    /*@Inject(method = "chat(Ljava/lang/String;)V", at = @At("HEAD"), cancellable = true)
    private void keel$localSettings(String command, CallbackInfo ci) {
        if (!"/keel gui".equals(command)) return;
    *///?} else if <1.19.3 {
    /*@Inject(method = "handleChatInput", at = @At("HEAD"), cancellable = true)
    private void keel$localSettings(String command, boolean history,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> ci) {
        if (!"/keel gui".equals(command)) return;
    *///?} else {
    @Inject(method = "sendCommand", at = @At("HEAD"), cancellable = true)
    private void keel$localSettings(String command, CallbackInfo ci) {
        if (!"keel gui".equals(command)) return;
    //?}
        var game = Minecraft.getInstance();
        var connection = game.getConnection();
        if (connection == null) return;
        //? if >=26.4 {
        /*var parsed = connection.commandSuggestions().parse(command, connection.getSuggestionsProvider()).parseResults();
        if (!parsed.getReader().canRead() && parsed.getContext().getCommand() != null) return;
        *///?} else {
        if (connection.getCommands().findNode(List.of("keel", "gui")) != null) return;
        //?}
        //? if >=1.19.1 && <1.19.3 {
        /*ci.setReturnValue(true);
        *///?} else {
        ci.cancel();
        //?}
        //? if >=1.21.2 {
        /*game.schedule(() -> {
        *///?} else {
        game.tell(() -> {
        //?}
            if (game.getConnection() == connection && ConfigScreen.current() == null) ConfigScreen.local();
        });
    }
}
