package dev.keel.mc.mixin;

import com.mojang.brigadier.CommandDispatcher;
import dev.keel.mc.command.KeelCommand;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Registers {@code /keel} on dedicated and integrated servers. */
@Mixin(Commands.class)
abstract class CommandsMixin {
    //? if >=26.4 {
    /*@Inject(method = "registerVanillaCommands", at = @At("TAIL"))
    private static void keel$register(CommandDispatcher<CommandSourceStack> dispatcher,
                                      Commands.CommandSelection selection, CommandBuildContext context, CallbackInfo ci) {
        KeelCommand.register(dispatcher);
    }
    *///?} else {
    @Shadow
    @Final
    private CommandDispatcher<CommandSourceStack> dispatcher;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void keel$register(Commands.CommandSelection selection, CommandBuildContext context, CallbackInfo ci) {
        KeelCommand.register(dispatcher);
    }
    //?}
}
