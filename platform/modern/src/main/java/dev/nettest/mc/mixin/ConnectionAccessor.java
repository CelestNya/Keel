package dev.nettest.mc.mixin;

import io.netty.channel.Channel;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes the Netty channel behind a connection. */
@Mixin(Connection.class)
public interface ConnectionAccessor {
    @Accessor("channel")
    Channel nettest$channel();
}
