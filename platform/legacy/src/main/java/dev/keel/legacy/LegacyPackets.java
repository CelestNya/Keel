package dev.keel.legacy;

import dev.keel.core.config.KeelConfig;
import dev.keel.core.nativeio.NativeSession;
import dev.keel.core.nativeio.QuicStats;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.QuicChannel;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.chunk.ChunkStats;
import dev.keel.netty.play.PayloadCache;
import dev.keel.netty.play.PlayCompression;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Event-loop packet hooks. Identify packets by the loader's class name, independent of FML ID changes. */
public final class LegacyPackets {
    //? if terrain_anvil {
    /*static final ChunkCache.Format TERRAIN = ChunkCache.Format.ANVIL;
    *///?} else if terrain_paletted {
    /*static final ChunkCache.Format TERRAIN = ChunkCache.Format.PALETTED;
    *///?} else {
    static final ChunkCache.Format TERRAIN = ChunkCache.Format.HEIGHTMAPS;
    //?}

    private static final ClassValue<String> TYPES = new ClassValue<String>() {
        @Override protected String computeValue(Class<?> type) {
            String name = type.getName();
            name = name.substring(name.lastIndexOf('.') + 1);
            switch (name) {
                case "C00Handshake": case "CHandshakePacket": case "class_2889": return "intention";
                case "C00PacketLoginStart": case "CPacketLoginStart": case "CLoginStartPacket": case "class_2915": return "hello";
                case "S02PacketLoginSuccess": return "login_success_1_7";
                case "SPacketLoginSuccess": case "SLoginSuccessPacket": case "class_2901": return "game_profile";
                case "S01PacketJoinGame": case "SPacketJoinGame": case "SJoinGamePacket": case "class_2678": return "login";
                case "S07PacketRespawn": case "SPacketRespawn": case "SRespawnPacket": case "class_2724": return "respawn";
                case "S21PacketChunkData": case "SPacketChunkData": case "SChunkDataPacket": case "class_2672": return "level_chunk_with_light";
                case "S26PacketMapChunkBulk": return "bulk_chunk";
                case "SUpdateLightPacket": case "class_2676": return "light_update";
                case "S3FPacketCustomPayload": case "C17PacketCustomPayload": case "SPacketCustomPayload": case "CPacketCustomPayload":
                case "SCustomPayloadPlayPacket": case "CCustomPayloadPacket": case "class_2658": case "class_2817": return "custom_payload";
                case "S14PacketEntity$S15PacketEntityRelMove": case "SPacketEntity$S15PacketEntityRelMove":
                case "SEntityPacket$RelativeMovePacket": case "class_2684$class_2685": return "move_entity_pos";
                case "S14PacketEntity$S17PacketEntityLookMove": case "SPacketEntity$S17PacketEntityLookMove":
                case "SEntityPacket$MovePacket": case "class_2684$class_2686": return "move_entity_pos_rot";
                case "S14PacketEntity$S16PacketEntityLook": case "SPacketEntity$S16PacketEntityLook":
                case "SEntityPacket$LookPacket": case "class_2684$class_2687": return "move_entity_rot";
                case "S19PacketEntityHeadLook": case "SPacketEntityHeadLook": case "SEntityHeadLookPacket": case "class_2726": return "rotate_head";
                case "S12PacketEntityVelocity": case "SPacketEntityVelocity": case "SEntityVelocityPacket": case "class_2743": return "set_entity_motion";
                case "S18PacketEntityTeleport": case "SPacketEntityTeleport": case "SEntityTeleportPacket": case "class_2777": return "teleport_entity";
                case "S35PacketUpdateTileEntity": case "SPacketUpdateTileEntity": case "SUpdateTileEntityPacket": case "class_2622": return "block_entity_data";
                case "C02PacketUseEntity": case "CPacketUseEntity": case "CUseEntityPacket": case "class_2824": return "interact";
                case "C07PacketPlayerDigging": case "CPacketPlayerDigging": case "CPlayerDiggingPacket": case "class_2846": return "player_action";
                case "C08PacketPlayerBlockPlacement": case "CPacketPlayerTryUseItemOnBlock": case "CPlayerTryUseItemOnBlockPacket": case "class_2885": return "use_item_on";
                case "CPacketPlayerTryUseItem": case "CPlayerTryUseItemPacket": case "class_2886": return "use_item";
                case "C0EPacketClickWindow": case "CPacketClickWindow": case "CClickWindowPacket": case "class_2813": return "container_click";
                default: return name;
            }
        }
    };

    final ConnectionMetrics metrics;
    volatile ChunkStats chunks;
    volatile String player = "login";
    private String scope;
    //? if launchwrapper {
    /*dev.keel.netty.ForgeTerrain negotiation;

    private void negotiate(Channel channel, String type, ByteBuf data, boolean outbound) {
        if (negotiation == null) return;
        if ("custom_payload".equals(type)) negotiation.payload(channel, data, outbound);
        if ("login".equals(type) || metrics.optimized()) negotiation = null;
    }
    *///?}
    private int start;
    private int outputSize;
    private long nextPressureSample;

    LegacyPackets(ConnectionMetrics metrics) { this.metrics = metrics; }

    public static void mark(ChannelHandlerContext ctx, ByteBuf in, List<?> out) {
        LegacyPackets state = StreamTotals.of(ctx.channel());
        if (state != null) {
            state.start = in.readerIndex();
            state.outputSize = out.size();
        }
    }

    public static void decoded(ChannelHandlerContext ctx, ByteBuf in, List<?> out) {
        Channel channel = ctx.channel();
        LegacyPackets state = StreamTotals.of(channel);
        if (state == null || out.size() <= state.outputSize) return;
        Object packet = out.get(out.size() - 1);
        String type = TYPES.get(packet.getClass());
        int index = state.start;
        int length = in.readerIndex() - index;
        state.metrics.packetReceived(type, in, index, length);
        //? if launchwrapper {
        /*if (state.negotiation != null) state.negotiate(channel, type, in.slice(index, length), false);
        *///?}
        if (state.metrics.server()) {
            if ("hello".equals(type)) state.identity(channel, type, in.slice(index, length));
        } else if ("login".equals(type) || "respawn".equals(type)) {
            StreamTotals.client = state.metrics;
            state.enter(channel, packet, in.slice(index, length), "login".equals(type));
        } else if ("custom_payload".equals(type)) {
            PayloadCache cache = PayloadCache.of(channel);
            if (cache != null) cache.remember(channel, in, index, length);
        }
    }

    public static void encoded(ChannelHandlerContext ctx, Object packet, ByteBuf out) {
        Channel channel = ctx.channel();
        LegacyPackets state = StreamTotals.of(channel);
        if (state == null || !out.isReadable()) return;
        String type = TYPES.get(packet.getClass());
        state.metrics.packetSent(type, out, out.readerIndex(), out.readableBytes());
        //? if launchwrapper {
        /*state.negotiate(channel, type, out, true);
        *///?}
        if (!state.metrics.server()) {
            if ("intention".equals(type) || "hello".equals(type)) state.identity(channel, type, out.slice());
            return;
        }
        if (!state.metrics.optimized()) return;
        if ("custom_payload".equals(type)) {
            PayloadCache cache = PayloadCache.of(channel);
            if (cache != null && cache.encode(out, LegacyNetwork.settings().publicChannels())) return;
        }
        ChunkCache.Format format = null;
        if ("level_chunk_with_light".equals(type)) {
            format = TERRAIN;
        } else if ("bulk_chunk".equals(type)) format = ChunkCache.Format.BULK;
        else if ("light_update".equals(type)) format = ChunkCache.Format.LIGHT_MASKS;
        if (format != null) {
            state.chunks = state.metrics.chunkStats();
            state.samplePressure();
            ChunkCache.encode(channel, out, 0, 0, format);
        }
        PlayCompression.encode(channel, type, out);
    }

    /** Without batch ACKs use the transport's current queue and RTT, at most once per tick. */
    private void samplePressure() {
        QuicChannel quic = metrics.quic();
        if (quic == null || !quic.supports(NativeSession.CAPABILITY_ADAPTIVE_COMPRESSION)) return;
        KeelConfig config = LegacyNetwork.settings();
        if (config.interactionAware() && metrics.interacting(config.interactionHoldMillis())) {
            quic.setBandwidthLimited(false);
            return;
        }
        long now = System.nanoTime();
        if (now - nextPressureSample < 0 && nextPressureSample != 0) return;
        nextPressureSample = now + 50000000L;
        QuicStats stats = quic.quicStats();
        quic.setBandwidthLimited(stats != null && !stats.recovering() && (stats.queuedBytes() >= 3072
                || stats.minRttMicros() > 0 && stats.rttMicros() - stats.minRttMicros() > config.targetQueueMillis() * 500L));
    }

    private static int readInt(ByteBuf data) {
        int v = 0;
        for (int shift = 0; shift < 32; shift += 7) {
            int b = data.readUnsignedByte();
            v |= (b & 127) << shift;
            if (b < 128) return v;
        }
        throw new IllegalArgumentException();
    }

    private void identity(Channel channel, String type, ByteBuf data) {
        try {
            readInt(data);
            boolean hello = "hello".equals(type);
            int protocol = hello ? 0 : readInt(data);
            int size = readInt(data);
            if (size < 1 || size > (hello ? 64 : 1024)) return;
            String text = data.toString(data.readerIndex(), size, StandardCharsets.UTF_8);
            data.skipBytes(size);
            if (hello) {
                if (text.matches("[A-Za-z0-9_]{1,16}")) {
                    player = text;
                    if (scope != null) scope += "/" + text;
                } else scope = null;
            } else {
                InetSocketAddress peer = (InetSocketAddress) channel.remoteAddress();
                scope = protocol + "/" + size + "/" + text + "/" + data.readUnsignedShort() + "/" + peer.getAddress().getHostAddress() + ":" + peer.getPort();
            }
        } catch (IllegalArgumentException | IndexOutOfBoundsException unsupported) {
            scope = null;
        }
    }

    private void enter(Channel channel, Object packet, ByteBuf data, boolean login) {
        if (!metrics.optimized()) return;
        chunks = metrics.chunkStats();
        KeelConfig config = LegacyNetwork.settings();
        if (login && scope != null) {
            PayloadCache cache = PayloadCache.of(channel);
            if (cache != null) cache.start(channel, LegacyNetwork.terrain, scope, config.publicChannels());
            if (config.persistentChunks()) ChunkCache.startPersistence(channel, LegacyNetwork.terrain, scope);
        }
        if (chunks == null || !config.persistentChunks()) return;
        //? if launchwrapper {
        /*readInt(data);
        if (login) data.skipBytes(5);
        int dimension = login && "S01PacketJoinGame".equals(packet.getClass().getSimpleName())
                ? data.readByte() : data.readInt();
        ChunkCache.dimension(channel, dimension == 0 ? "minecraft:overworld" : "legacy:" + dimension);
        *///?} else {
        try {
            //? if fabric {
            /*String method = login ? "method_29176" : "method_11779";
            String location = "method_29177";
            *///?} else {
            String method = login ? "func_240819_i_" : "func_240827_c_";
            String location = "func_240901_a_";
            //?}
            Object key = packet.getClass().getMethod(method).invoke(packet);
            ChunkCache.dimension(channel, key.getClass().getMethod(location).invoke(key).toString());
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Could not identify the legacy dimension", error);
        }
        //?}
    }
}
