package dev.keel.mc.mixin;

import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

//? if <1.20.2 {
/*@Mixin(net.minecraft.server.network.ServerGamePacketListenerImpl.class)
*///?} else {
@Mixin(net.minecraft.server.network.ServerCommonPacketListenerImpl.class)
//?}
public interface ServerListenerAccessor {
    @Accessor("connection")
    Connection keel$connection();
}
