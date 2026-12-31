package dev.keel.mc.config;

import dev.keel.mc.client.ConfigScreen;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

@EventBusSubscriber(modid = "keel")
public final class NeoConfigNetwork {
    private NeoConfigNetwork() {}

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playBidirectional(ConfigMessage.TYPE, ConfigMessage.CODEC, (message, ctx) -> {
            if (ctx.listener() instanceof ServerGamePacketListenerImpl game) ConfigService.receive(game, message);
            else if (ctx.flow().isClientbound()) ConfigScreen.receive(ctx.listener(), message);
        });
    }
}
