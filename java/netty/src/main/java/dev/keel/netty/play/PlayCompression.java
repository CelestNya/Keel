package dev.keel.netty.play;

import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.QuicChannel;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

/** Clientbound transforms on the logical channel, independent of terrain caching. */
public final class PlayCompression {
    static final int ENTITY = 0x80;
    static final int LIGHT = 0xe0;
    static final int ESCAPE = 0xe1;
    private static final AttributeKey<PlayCompression> KEY = AttributeKey.valueOf("keel:play");

    private EntityCodec entities;
    private LightCodec lights;

    public static void install(Channel channel, boolean server, String splitter) {
        if (!(channel instanceof QuicChannel) || !((QuicChannel) channel).supports(NativeSession.CAPABILITY_PLAY)) {
            return;
        }
        if (server) {
            channel.attr(KEY).setIfAbsent(new PlayCompression());
        } else if (channel.pipeline().get(PlayDecoder.class) == null) {
            channel.pipeline().addAfter(splitter, "keel_play", new PlayDecoder());
        }
    }

    public static void encode(Channel channel, String name, ByteBuf packet) {
        PlayCompression codec = channel.attr(KEY).get();
        if (codec != null) {
            try {
                codec.encode(name, packet);
            } catch (RuntimeException failure) {
                // Never use a partially advanced history for a later write.
                channel.close();
                throw failure;
            }
        }
    }

    void encode(String name, ByteBuf packet) {
        if (!packet.isReadable()) {
            return;
        }
        int start = packet.readerIndex();
        int id = packet.getUnsignedByte(start);
        if (id >= ENTITY) {
            // Preserve multi-byte packet IDs, including ones from modded registries.
            if (id <= ESCAPE) {
                packet.ensureWritable(1);
                for (int i = packet.writerIndex(); i > start; i--) {
                    packet.setByte(i, packet.getByte(i - 1));
                }
                packet.setByte(start, ESCAPE).writerIndex(packet.writerIndex() + 1);
            }
            return;
        }
        if ("light_update".equals(name)) {
            if (lights == null) {
                lights = new LightCodec();
            }
            lights.encode(packet);
            return;
        }
        EntityCodec.Kind kind = EntityCodec.kind(name);
        if (kind != null) {
            if (entities == null) {
                entities = new EntityCodec();
            }
            entities.encode(kind, packet);
        }
    }
}
