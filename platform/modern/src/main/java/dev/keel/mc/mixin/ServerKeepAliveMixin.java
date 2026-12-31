package dev.keel.mc.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.keel.netty.QuicChannel;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Keep the normal challenge cadence, but allow a reply to span recovery. */
//? if !configuration {
/*@Mixin(net.minecraft.server.network.ServerGamePacketListenerImpl.class)
*///?} else {
@Mixin(net.minecraft.server.network.ServerCommonPacketListenerImpl.class)
//?}
abstract class ServerKeepAliveMixin {
    @Shadow @Final protected Connection connection;
    @Shadow private boolean keepAlivePending;

    // Chain with timeout modifiers such as Connectivity's, preserving longer deadlines.
    //? if !configuration {
    /*@ModifyExpressionValue(method = "tick", at = @At(value = "CONSTANT", args = "longValue=15000"))
    *///?} else {
    @ModifyExpressionValue(method = "keepConnectionAlive", at = @At(value = "CONSTANT", args = "longValue=15000"))
    //?}
    private long keel$replyDeadline(long deadline) {
        if (keepAlivePending) {
            var channel = ((ConnectionAccessor) connection).keel$channel();
            if (channel instanceof QuicChannel || dev.keel.netty.TcpGameChannel.canResume(channel)) {
                return Math.max(deadline, 30000L);
            }
        }
        return deadline;
    }
}
