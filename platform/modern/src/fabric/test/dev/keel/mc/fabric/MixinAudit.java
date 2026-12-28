package dev.keel.mc.fabric;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.knot.Knot;
import org.spongepowered.asm.mixin.MixinEnvironment;

/** Load every configured target through Fabric's transformer without running the game entrypoint. */
public final class MixinAudit {
    public static void main(String[] args) throws Exception {
        ClassLoader game = new Knot(EnvType.CLIENT).init(new String[0]);
        if (!FabricLoader.getInstance().isModLoaded("keel")) throw new AssertionError("Keel not discovered");
        Class<?> connection = Class.forName("net.minecraft.network.Connection", false, game);
        Class<?> accessor = Class.forName("dev.keel.mc.mixin.ConnectionAccessor", false, game);
        if (!accessor.isAssignableFrom(connection)) throw new AssertionError("Connection accessor not applied");
        MixinEnvironment.getCurrentEnvironment().audit();
    }
}
