package dev.keel.mc.neoforge.mixin;

//? if neoforge && >=1.21 {
/*import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;

// LAN clients combine the datagram's source IP with the port in the announcement.
//? if >=26.4 {
/^@Mixin(net.neoforged.neoforge.server.dedicated.DedicatedLanServerPinger.class)
^///?} else {
@Mixin(net.minecraft.client.server.LanServerPinger.class)
//?}
abstract class LanServerPingerMixin {
    @Shadow @Final private DatagramSocket socket;

    @Redirect(method = "<init>", at = @At(value = "NEW", target = "()Ljava/net/DatagramSocket;", remap = false))
    private DatagramSocket keel$bindAnnouncement() throws SocketException {
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server != null && server.getConnection() instanceof ListenerAccessor listener) {
            var channels = listener.keel$listeners();
            synchronized (channels) {
                for (var bound : channels) {
                    if (bound.channel().localAddress() instanceof InetSocketAddress local
                            && local.getPort() == server.getPort() && local.getAddress().isLoopbackAddress()) {
                        return new DatagramSocket(new InetSocketAddress(local.getAddress(), 0));
                    }
                }
            }
        }
        return new DatagramSocket();
    }

    // Send directly to the local detector on UDP 4445. Multicast would advertise
    // the NIC's address even though the game cannot accept connections there.
    @ModifyArg(method = "run", at = @At(value = "INVOKE", remap = false,
            target = "Ljava/net/DatagramPacket;<init>([BILjava/net/InetAddress;I)V"), index = 2)
    private InetAddress keel$announcementTarget(InetAddress group) {
        InetAddress local = socket.getLocalAddress();
        return local != null && local.isLoopbackAddress() ? local : group;
    }
}
*///?}
