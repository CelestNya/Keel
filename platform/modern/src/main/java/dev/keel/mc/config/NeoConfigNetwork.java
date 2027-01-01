package dev.keel.mc.config;

import dev.keel.mc.client.ConfigScreen;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.neoforged.bus.api.SubscribeEvent;
//? if packettypes {
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
//?} else {
/*import net.neoforged.fml.common.Mod.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlerEvent;
*///?}

// FML 4+ routes subscribers automatically. Earlier releases default to the game bus.
//? if <1.21 {
/*@EventBusSubscriber(modid = "keel", bus = EventBusSubscriber.Bus.MOD)
*///?} else {
@EventBusSubscriber(modid = "keel")
//?}
public final class NeoConfigNetwork {
    private NeoConfigNetwork() {}

    @SubscribeEvent
    //? if packettypes {
    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playBidirectional(ConfigPayload.TYPE, ConfigPayload.CODEC,
                (payload, ctx) -> receive(payload, ctx.connection(), ctx.flow()));
    }
    //?} else {
    /*public static void register(RegisterPayloadHandlerEvent event) {
        event.registrar("keel").optional().play(ConfigPayload.ID,
                buf -> new ConfigPayload(dev.keel.netty.ConfigCodec.read(buf)),
                (payload, ctx) -> receive(payload, ctx.channelHandlerContext().pipeline().get(Connection.class), ctx.flow()));
    }
    *///?}

    private static void receive(ConfigPayload payload, Connection connection, PacketFlow flow) {
        if (connection == null) return;
        var listener = connection.getPacketListener();
        if (listener instanceof ServerGamePacketListenerImpl game) ConfigServer.receive(game, payload.message());
        else if (flow == PacketFlow.CLIENTBOUND) ConfigScreen.receive(listener, payload.message());
    }
}
