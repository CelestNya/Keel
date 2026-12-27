package dev.keel.mc.mixin;

import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

//? if !configuration {
/*@Mixin(net.minecraft.server.network.ServerGamePacketListenerImpl.class)
*///?} else {
@Mixin(net.minecraft.server.network.ServerCommonPacketListenerImpl.class)
//?}
public interface ServerListenerAccessor {
    @Accessor("connection")
    Connection keel$connection();
}
