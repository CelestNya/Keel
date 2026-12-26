package dev.keel.mc.neoforge.mixin;

import io.netty.channel.ChannelFuture;
import net.minecraft.server.network.ServerConnectionListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(ServerConnectionListener.class)
public interface ListenerAccessor {
    @Accessor("channels") List<ChannelFuture> keel$listeners();
}
