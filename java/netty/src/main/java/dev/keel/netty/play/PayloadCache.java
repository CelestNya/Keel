package dev.keel.netty.play;

import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.KeelSession;
import dev.keel.netty.NettyTransport;
import dev.keel.netty.PayloadChannel;
import dev.keel.netty.VarInts;
import dev.keel.netty.chunk.storage.TerrainCell;
import dev.keel.netty.chunk.storage.TerrainRange;
import dev.keel.netty.chunk.storage.TerrainStore;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.MessageToMessageDecoder;
import io.netty.util.AttributeKey;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.zip.CRC32;

/** Negotiated references to public custom payload blocks already verified and pinned by the client. */
public final class PayloadCache extends MessageToMessageDecoder<ByteBuf> {
    private static final AttributeKey<PayloadCache> KEY = NettyTransport.key("keel:public_payloads");
    private static final int BLOCK = TerrainStore.MAX_BYTES;
    private static final int LIMIT = 128;
    private static final int MAX_PACKET = 1 << 20;
    private static final int MAX_READ = 16 << 20;
    private static final int MARKER = 0xfeffffff; // VarInt -2 followed by 0x0f
    private static final TerrainCell UNUSED = TerrainCell.at(0, 0);
    private final boolean server;
    private boolean legacy;
    private final Map<ByteBuffer, Integer> ids = new HashMap<>();
    private final List<TerrainRange> pinned = new ArrayList<>();
    private final CRC32 crc = new CRC32();
    private int advertised;
    private int offers;
    private int remaining = MAX_READ;
    private TerrainStore store;
    private Set<String> allowed = Collections.emptySet();
    private boolean loading;
    private boolean[] reused;
    private int attempts;
    private volatile long saved;
    private volatile long hits;
    private volatile int uploaded;

    PayloadCache(boolean server) { this.server = server; }

    static void install(Channel channel, boolean server, String splitter) {
        if (!KeelSession.supports(channel, NativeSession.CAPABILITY_PAYLOAD_CACHE)) return;
        PayloadCache cache = new PayloadCache(server);
        ConnectionMetrics metrics = ConnectionMetrics.of(channel);
        cache.legacy = metrics != null && metrics.hasLegacyPayloads();
        if (channel.attr(KEY).setIfAbsent(cache) != null) return;
        channel.pipeline().addAfter(splitter, "keel_public", cache);
        channel.closeFuture().addListener(done -> {
            channel.attr(KEY).set(null);
            if (cache.store != null && !cache.pinned.isEmpty()) {
                // Drop stale entries at disconnect, never while references may be in flight.
                List<TerrainRange> recent = new ArrayList<>();
                for (int i = 0; i < cache.pinned.size(); i++) {
                    if (cache.reused == null || i >= cache.reused.length || cache.reused[i]) recent.add(cache.pinned.get(i));
                }
                if (cache.attempts > 0 || cache.hits > 0) cache.store.replace(recent);
            }
            cache.ids.clear();
            cache.pinned.clear();
        });
    }

    public static PayloadCache of(Channel channel) { return channel.attr(KEY).get(); }
    private String name(ByteBuf packet, int index, int size) {
        if (!legacy) return PayloadChannel.name(packet, index, size);
        String name = PayloadChannel.legacyName(packet, index, size);
        return name == null ? null : "legacy:" + name;
    }
    public long hits() { return hits; }
    public long saved() { return saved; }
    public int uploaded() { return uploaded; }

    public void start(Channel channel, Path directory, String scope, Set<String> channels) {
        if (server || store != null || channels.isEmpty()) return;
        allowed = channels;
        // Changing the allowlist invalidates all previous offers.
        store = new TerrainStore(directory.resolve("public"), scope + "/v1/" + String.join(",", channels), LIMIT);
        loading = true;
        store.load(entries -> {
            if (!channel.isActive()) return;
            try {
                channel.eventLoop().execute(() -> {
                    if (!channel.isActive()) return;
                    loading = false;
                    for (TerrainRange entry : entries) pin(entry);
                    reused = new boolean[pinned.size()];
                    announce(channel);
                });
            } catch (RejectedExecutionException ignored) {
                // Event loop shut down during disk I/O.
            }
        });
    }

    private void pin(TerrainRange entry) {
        Integer previous = ids.putIfAbsent(entry.identifier(), pinned.size());
        if (previous == null) pinned.add(entry);
        else if (reused != null && previous < reused.length) reused[previous] = true;
    }

    /** Only called for a successfully decoded clientbound custom payload. */
    public void remember(Channel channel, ByteBuf packet, int index, int size) {
        if (server || store == null || loading || size < BLOCK || size > MAX_PACKET || attempts >= 1024
                || !allowed.contains(name(packet, index, size))) return;
        if (pinned.size() == LIMIT) {
            // A full stale snapshot needs a cold refresh next login. Do not
            // allocate a second set of replacement blocks during this one.
            attempts++;
            return;
        }
        // Bound work even for an unending stream containing the same large packet.
        for (int pos = 0; pos + TerrainStore.MIN_BYTES <= size && pinned.size() < LIMIT && attempts < 1024; pos += BLOCK) {
            attempts++;
            byte[] data = new byte[Math.min(BLOCK, size - pos)];
            packet.getBytes(index + pos, data);
            pin(new TerrainRange(UNUSED, data));
        }
        if (advertised == 0 || pinned.size() == LIMIT || pinned.size() - advertised >= 32) announce(channel);
    }

    private void announce(Channel channel) {
        int count = pinned.size() - advertised;
        ChannelHandlerContext ctx = channel.pipeline().context("prepender");
        if (count == 0 || ctx == null || !channel.isActive()) return;
        int size = 5 + count * TerrainStore.DIGEST_BYTES;
        ByteBuf out = ctx.alloc().buffer(size + 2);
        VarInts.write(out, size);
        out.writeInt(MARKER).writeByte(15);
        while (advertised < pinned.size()) out.writeBytes(pinned.get(advertised++).identifier());
        uploaded += size;
        ctx.writeAndFlush(out).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
    }

    private void accept(ByteBuf in) {
        int bytes = in.readableBytes();
        if (++offers > 5 || bytes == 0 || bytes % 32 != 0 || bytes / 32 > LIMIT - advertised) {
            throw new CorruptedFrameException("Invalid payload offer");
        }
        uploaded += bytes + 5;
        while (in.isReadable()) {
            byte[] id = new byte[32];
            in.readBytes(id);
            ids.put(ByteBuffer.wrap(id), advertised++);
        }
    }

    /** Missing, changed or not-yet-advertised blocks always go literally. */
    public boolean encode(ByteBuf packet, Set<String> channels) {
        int size = packet.readableBytes();
        int start = packet.readerIndex();
        if (!server || ids.isEmpty() || size < BLOCK || size > MAX_PACKET
                || !channels.contains(name(packet, start, size))) return false;
        int count = (size + BLOCK - 1) / BLOCK;
        byte[] tokens = new byte[count];
        byte[] scratch = new byte[BLOCK];
        int reused = 0;
        int references = 0;
        crc.reset();
        for (int i = 0; i < count; i++) {
            int n = Math.min(BLOCK, size - i * BLOCK);
            if (n != BLOCK) scratch = new byte[n];
            packet.getBytes(start + i * BLOCK, scratch);
            crc.update(scratch);
            Integer token = ids.get(ByteBuffer.wrap(TerrainStore.digest(scratch)));
            // The first block includes the channel name. A common tail alone
            // cannot establish that the client opted in to this channel.
            if (i == 0 && token == null) return false;
            if (token != null) {
                tokens[i] = (byte) (token + 1);
                reused += n;
                references++;
            }
        }
        int overhead = 13 + count;
        if (reused <= overhead) return false;
        ByteBuf encoded = packet.alloc().buffer(size - reused + overhead);
        try {
            encoded.writeInt(MARKER).writeByte(15).writeInt(size).writeInt((int) crc.getValue()).writeBytes(tokens);
            for (int i = 0; i < count; i++) {
                if (tokens[i] == 0) encoded.writeBytes(packet, start + i * BLOCK, Math.min(BLOCK, size - i * BLOCK));
            }
            packet.writerIndex(start).writeBytes(encoded);
            hits += references;
            saved += reused - overhead;
            return true;
        } finally {
            encoded.release();
        }
    }

    @Override protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        int start = in.readerIndex();
        if (in.readableBytes() < 5 || in.getInt(start) != MARKER || in.getByte(start + 4) != 15) {
            out.add(in.retain());
            return;
        }
        ByteBuf packet = null;
        try {
            in.skipBytes(5);
            if (server) { accept(in); return; }
            int size = in.readInt();
            int expected = in.readInt();
            if (size < BLOCK || size > MAX_PACKET || size > remaining) throw new CorruptedFrameException("Payload limit");
            remaining -= size;
            ByteBuf tokens = in.readSlice((size + BLOCK - 1) / BLOCK);
            packet = ctx.alloc().buffer(size, size);
            while (tokens.isReadable()) {
                int token = tokens.readUnsignedByte();
                int n = Math.min(BLOCK, packet.writableBytes());
                if (token == 0) packet.writeBytes(in, n);
                else {
                    if (token > advertised) throw new CorruptedFrameException("Unknown payload token");
                    if (reused != null && token <= reused.length) reused[token - 1] = true;
                    byte[] bytes = pinned.get(token - 1).data();
                    if (bytes.length != n) throw new CorruptedFrameException("Payload length mismatch");
                    packet.writeBytes(bytes);
                    hits++;
                }
            }
            crc.reset();
            crc.update(packet.nioBuffer());
            if (in.isReadable() || expected != (int) crc.getValue() || !allowed.contains(name(packet, 0, size))) {
                throw new CorruptedFrameException("Invalid public payload");
            }
            saved += size - (in.readerIndex() - start);
            out.add(packet);
            packet = null;
        } catch (RuntimeException error) {
            ctx.close();
            throw error;
        } finally {
            if (packet != null) packet.release();
        }
    }

    @Override public void channelReadComplete(ChannelHandlerContext ctx) throws Exception {
        remaining = MAX_READ;
        super.channelReadComplete(ctx);
    }
}
