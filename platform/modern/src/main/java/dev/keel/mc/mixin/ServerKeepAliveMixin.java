package dev.keel.mc.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.keel.netty.QuicChannel;
import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Keep the normal challenge cadence, but allow a QUIC reply to span recovery. */
@Mixin(ServerCommonPacketListenerImpl.class)
abstract class ServerKeepAliveMixin {
    @Shadow @Final protected Connection connection;
    @Shadow private boolean keepAlivePending;

    // Chain with timeout modifiers such as Connectivity's, preserving longer deadlines.
    @ModifyExpressionValue(method = "keepConnectionAlive", at = @At(value = "CONSTANT", args = "longValue=15000"))
    private long keel$replyDeadline(long deadline) {
        if (keepAlivePending && ((ConnectionAccessor) connection).keel$channel() instanceof QuicChannel) {
            return Math.max(deadline, 30000L);
        }
        return deadline;
    }
}
