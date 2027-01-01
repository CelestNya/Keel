// NeoForge's patched registries require a running FML loader during bootstrap.
//? if !neofml || <26.4 {
package dev.keel.mc;

import com.mojang.brigadier.CommandDispatcher;
import dev.keel.mc.command.KeelCommand;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GuiCommandTest {
    private static CommandSourceStack source(int permission) {
        //? if >=1.21.11 {
        /*var level = net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(
                net.minecraft.server.permissions.PermissionLevel.byId(permission));
        *///?} else {
        var level = permission;
        //?}
        return new CommandSourceStack(CommandSource.NULL, Vec3.ZERO, Vec2.ZERO, null, level,
                //? if <1.19 {
                /*"test", new net.minecraft.network.chat.TextComponent("test"),
                *///?} else if <26.3 {
                "test", Component.literal("test"),
                //?}
                (net.minecraft.server.MinecraftServer) null, null);
    }

    @Test void openingTheRootDoesNotExposeDiagnosticsOrRecording() {
        //? if >=1.21.11 {
        /*net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        *///?}
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        KeelCommand.register(dispatcher);
        var keel = dispatcher.getRoot().getChild("keel");
        assertTrue(keel.canUse(source(0)));
        assertNotNull(keel.getChild("gui").getCommand());
        assertNull(keel.getChild("config"));
        //? if >=26.4 {
        /*assertDoesNotThrow(() -> net.minecraft.commands.SuggestionBox.fromFullTree(dispatcher));
        *///?} else {
        assertFalse(keel.getChild("gui").canUse(source(4)), "Console has no client screen");
        //?}
        for (var child : keel.getChildren()) {
            if (child.getName().equals("gui")) continue;
            int required = child.getName().equals("trace") ? 4 : 2;
            assertFalse(child.canUse(source(required - 1)), child.getName());
            assertTrue(child.canUse(source(required)), child.getName());
        }
    }
}
//?}
