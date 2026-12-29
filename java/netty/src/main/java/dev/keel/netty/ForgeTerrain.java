package dev.keel.netty;

import dev.keel.core.config.KeelConfig;
import dev.keel.core.log.KeelLog;
import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.chunk.ChunkCache;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;

import java.nio.charset.StandardCharsets;

/** Terrain and optional stream TCP negotiation during the initial Forge REGISTER exchange on protocols 5 and 340. */
public final class ForgeTerrain {
    private static final byte[] REGISTER = "REGISTER".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] HANDSHAKE = "FML|HS".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] OFFER = "\0Keel|TS1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ANSWER = "\0Keel|TC1".getBytes(StandardCharsets.US_ASCII);
    // Keep the original terrain suffix last for older Keel peers.
    private static final byte[] HUD_OFFER = "\0Keel|HS1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] HUD_ANSWER = "\0Keel|HC1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] STREAM_OFFER = "\0Keel|ZS1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] STREAM_ANSWER = "\0Keel|ZC1".getBytes(StandardCharsets.US_ASCII);
    private final KeelConfig config;
    private boolean stream = true;
    private boolean traffic;
    private final boolean server;
    private boolean offered;
    private int options;

    private ForgeTerrain(boolean server, KeelConfig config) {
        this.server = server;
        this.config = config;
        traffic = config.serverTrafficSupported();
        options = (config.chunkRetention() ? 1 : 0) | (config.regionalOffers() ? 2 : 0);
    }

    public static ForgeTerrain start(Channel channel, boolean server, KeelConfig config) {
        return !(channel instanceof QuicChannel) && config != null && config.tcpEnabled()
                && config.chunkCacheEnabled() && NativeLibrary.isAvailable() ? new ForgeTerrain(server, config) : null;
    }

    /** Called only for pre-join payloads. The REGISTER packets themselves always use vanilla framing. */
    public void payload(Channel channel, ByteBuf data, boolean outbound) {
        // The server offers on its outgoing list. The client answers on its own list.
        boolean fromServer = server == outbound;
        if (fromServer == offered) return;
        int start = data.readerIndex();
        int length = data.readableBytes();
        boolean anvil = ChunkCache.format(channel) == ChunkCache.Format.ANVIL;
        int prefix = anvil ? 12 : 10;
        int id = fromServer ? (anvil ? 63 : 24) : (anvil ? 23 : 9);
        if (length < prefix + HANDSHAKE.length + 1 || data.getUnsignedByte(start) != id
                || data.getUnsignedByte(start + 1) != REGISTER.length || !matches(data, start + 2, REGISTER)
                || !matches(data, start + prefix, HANDSHAKE) || data.getByte(start + prefix + HANDSHAKE.length) != 0
                || (anvil && data.getUnsignedShort(start + 10) != length - prefix)) return;

        byte[] marker = offered ? ANSWER : OFFER;
        byte[] hud = offered ? HUD_ANSWER : HUD_OFFER;
        byte[] zstd = offered ? STREAM_ANSWER : STREAM_OFFER;
        stream &= ForgeStream.compatible(channel);
        if (outbound) {
            if (length + marker.length + 1 > 32767) return;
            traffic &= length + hud.length + marker.length + 1 <= 32767;
            stream &= length + (traffic ? hud.length : 0) + zstd.length + 2 + marker.length + 1 <= 32767;
            if (stream) data.writeBytes(zstd).writeByte('A' + config.compressionWindowLog() - 10)
                    .writeByte('A' + config.maxPeerWindowLog() - 10);
            if (traffic) data.writeBytes(hud);
            data.writeBytes(marker).writeByte('0' + options);
            if (anvil) data.setShort(start + 10, data.readableBytes() - prefix);
        } else {
            int end = data.writerIndex() - 1;
            if (!matches(data, end - marker.length, marker)) return;
            int peer = data.getUnsignedByte(end) - '0';
            if (peer < 0 || peer > 3 || (server && (peer & ~options) != 0)) return;
            int pos = end - marker.length - hud.length;
            traffic &= pos >= start + prefix + HANDSHAKE.length && matches(data, pos, hud);
            int windows = end - marker.length - (traffic ? hud.length : 0) - 2;
            stream &= windows - zstd.length >= start + prefix + HANDSHAKE.length
                    && matches(data, windows - zstd.length, zstd)
                    && compatibleWindows(data.getUnsignedByte(windows), data.getUnsignedByte(windows + 1));
            options &= peer;
        }
        if (!offered) {
            offered = true;
            return;
        }
        int features = NativeSession.CAPABILITY_CHUNK_CACHE;
        if (anvil) features |= NativeSession.CAPABILITY_ANVIL_LAYERS;
        if ((options & 1) != 0) features |= NativeSession.CAPABILITY_CHUNK_RETENTION;
        if ((options & 2) != 0) features |= NativeSession.CAPABILITY_REGIONAL_OFFERS;
        if (traffic) features |= NativeSession.CAPABILITY_SERVER_TRAFFIC;
        KeelSession.activate(channel, features);
        TrafficFeed.install(channel, server);
        String after = channel.pipeline().get("decompress") == null ? "splitter" : "decompress";
        ChunkCache.install(channel, server, after);
        if (stream) {
            ForgeStream.start(channel, config, server, after);
            return;
        }
        KeelLog.info("Keel TCP terrain " + (server ? "accepted from " : "connected to ") + channel.remoteAddress());
    }

    private boolean compatibleWindows(int send, int receive) {
        return send >= 'A' && send <= 'A' + config.maxPeerWindowLog() - 10
                && receive >= 'A' + config.compressionWindowLog() - 10 && receive <= 'R';
    }

    private static boolean matches(ByteBuf data, int offset, byte[] key) {
        for (int i = 0; i < key.length; ++i) if (data.getByte(offset + i) != key[i]) return false;
        return true;
    }
}
