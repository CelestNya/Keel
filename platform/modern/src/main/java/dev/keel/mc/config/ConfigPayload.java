package dev.keel.mc.config;

import dev.keel.core.config.ConfigMessage;
import dev.keel.netty.ConfigCodec;
import net.minecraft.network.FriendlyByteBuf;
//? if configuration {
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
//? if packettypes {
import net.minecraft.network.codec.StreamCodec;
//?}
//?} else {
/*import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;
*///?}
//? if identifier {
/*import net.minecraft.resources.Identifier;
*///?} else {
import net.minecraft.resources.ResourceLocation;
//?}

/** One wire format across the raw-buffer, payload and stream-codec APIs. */
public record ConfigPayload(ConfigMessage message)
        //? if configuration {
        implements CustomPacketPayload
        //?}
{
    //? if identifier {
    /*public static final Identifier ID = Identifier.parse(ConfigCodec.CHANNEL);
    *///?} else if >=1.21 {
    public static final ResourceLocation ID = ResourceLocation.parse(ConfigCodec.CHANNEL);
    //?} else {
    /*public static final ResourceLocation ID = new ResourceLocation(ConfigCodec.CHANNEL);
    *///?}

    //? if packettypes {
    public static final Type<ConfigPayload> TYPE = new Type<>(ID);
    public static final StreamCodec<FriendlyByteBuf, ConfigPayload> CODEC =
            CustomPacketPayload.codec(ConfigPayload::write, buf -> new ConfigPayload(ConfigCodec.read(buf)));
    @Override public Type<ConfigPayload> type() { return TYPE; }
    //?} else if configuration {
    /*@Override public ResourceLocation id() { return ID; }
    *///?}

    public void write(FriendlyByteBuf buf) { ConfigCodec.write(buf, message); }

    //? if configuration {
    public ClientboundCustomPayloadPacket toClient() { return new ClientboundCustomPayloadPacket(this); }
    public ServerboundCustomPayloadPacket toServer() { return new ServerboundCustomPayloadPacket(this); }
    //?} else {
    /*private FriendlyByteBuf data() {
        var buf = new FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        write(buf);
        return buf;
    }

    public ClientboundCustomPayloadPacket toClient() { return new ClientboundCustomPayloadPacket(ID, data()); }
    public ServerboundCustomPayloadPacket toServer() { return new ServerboundCustomPayloadPacket(ID, data()); }
    *///?}
}
