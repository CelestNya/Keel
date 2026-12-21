package dev.keel.netty.benchmark;

import dev.keel.core.nativeio.NativeSession;
import dev.keel.core.nativeio.QuicStats;
import dev.keel.netty.QuicChannel;
import io.netty.buffer.ByteBuf;

import java.util.concurrent.CompletableFuture;
import java.util.zip.CRC32;

/** Compare clients watching the same scene between two vanilla time updates (protocol 767). */
final class PlayWindow {
    final CompletableFuture<String> result = new CompletableFuture<>();
    private final CRC32 checksum = new CRC32();
    private final int ticks;
    private volatile boolean armed;
    private long start = -1;
    private long stream;
    private long down;
    private long up;
    private int entities;
    private int lights;
    private int chunks;
    private long bytes;

    PlayWindow(int seconds) {
        ticks = seconds * 20;
    }

    void arm() {
        armed = true;
    }

    void observe(QuicChannel channel, int id, ByteBuf data) {
        if (!armed || result.isDone()) {
            return;
        }
        if (id == 100) {
            long time = data.getLong(data.readerIndex());
            QuicStats stats = channel.quicStats();
            if (start < 0) {
                start = time;
                stream = channel.wireBytesReceived();
                down = stats.udpBytesReceived();
                up = stats.udpBytesSent();
            } else if (time - start >= ticks) {
                result.complete("play=" + channel.supports(NativeSession.CAPABILITY_PLAY)
                        + " from=" + start + " ticks=" + (time - start) + " chunks=" + chunks
                        + " entities=" + entities + " lights=" + lights + " raw=" + bytes
                        + " crc=" + checksum.getValue() + " stream_rx=" + (channel.wireBytesReceived() - stream)
                        + " udp_rx=" + (stats.udpBytesReceived() - down) + " udp_tx=" + (stats.udpBytesSent() - up));
            }
        } else if (start >= 0) {
            if (id == 39) {
                chunks++;
            } else if (id == 42) {
                lights++;
            } else if (id == 46 || id == 47 || id == 48 || id == 72 || id == 90 || id == 112) {
                entities++;
            } else {
                return;
            }
            bytes += data.readableBytes() + 1L;
            checksum.update(id);
            checksum.update(data.nioBuffer());
        }
    }
}
