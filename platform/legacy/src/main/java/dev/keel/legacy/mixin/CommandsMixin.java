package dev.keel.legacy.mixin;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.keel.legacy.Diagnostics;
import dev.keel.legacy.CommandSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_2170", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.command.Commands", remap = false)
//?}
abstract class CommandsMixin {
    @Shadow(aliases = {"field_197062_b", "field_9832"}) private CommandDispatcher<Object> dispatcher;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void keel$register(CallbackInfo ci) {
        LiteralArgumentBuilder<Object> root = LiteralArgumentBuilder.literal("keel");
        root.requires(source -> CommandSource.allowed(source, 2)).executes(ctx -> CommandSource.run(ctx.getSource(), "status", ""));
        for (String cmd : Diagnostics.COMMANDS) {
            LiteralArgumentBuilder<Object> child = LiteralArgumentBuilder.literal(cmd);
            child.executes(ctx -> CommandSource.run(ctx.getSource(), cmd, ""));
            if (cmd.equals("trace") || cmd.equals("packets")) {
                if (cmd.equals("trace")) child.requires(source -> CommandSource.allowed(source, 4));
                for (String arg : cmd.equals("trace") ? Diagnostics.TRACE : Diagnostics.PACKETS) {
                    child.then(LiteralArgumentBuilder.<Object>literal(arg).executes(ctx -> CommandSource.run(ctx.getSource(), cmd, arg)));
                }
            }
            root.then(child);
        }
        dispatcher.register(root);
    }
}
