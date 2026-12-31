//? if =1.21.1 {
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
        return new CommandSourceStack(CommandSource.NULL, Vec3.ZERO, Vec2.ZERO, null, permission,
                "test", Component.literal("test"), null, null);
    }

    @Test void openingTheRootDoesNotExposeDiagnosticsOrRecording() {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        KeelCommand.register(dispatcher);
        var keel = dispatcher.getRoot().getChild("keel");
        assertTrue(keel.canUse(source(0)));
        assertNotNull(keel.getChild("gui").getCommand());
        assertNull(keel.getChild("config"));
        assertFalse(keel.getChild("gui").canUse(source(4)), "Console has no client screen");
        for (var child : keel.getChildren()) {
            if (child.getName().equals("gui")) continue;
            int required = child.getName().equals("trace") ? 4 : 2;
            assertFalse(child.canUse(source(required - 1)), child.getName());
            assertTrue(child.canUse(source(required)), child.getName());
        }
    }
}
//?}
