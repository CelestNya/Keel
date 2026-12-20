package dev.keel.mc.mixin;

import dev.keel.netty.QuicChannel;
import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** Keep the normal challenge cadence, but allow a QUIC reply to span recovery. */
@Mixin(ServerCommonPacketListenerImpl.class)
abstract class ServerKeepAliveMixin {
    @Shadow @Final protected Connection connection;
    @Shadow private boolean keepAlivePending;

    @ModifyConstant(method = "keepConnectionAlive", constant = @Constant(longValue = 15000L))
    private long keel$replyDeadline(long vanilla) {
        if (keepAlivePending && ((ConnectionAccessor) connection).keel$channel() instanceof QuicChannel) {
            return 30000L;
        }
        return vanilla;
    }
}
