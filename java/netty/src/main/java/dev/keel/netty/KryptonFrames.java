package dev.keel.netty;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.MessageToMessageEncoder;

import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

/** Keel replaces vanilla zlib, so a clientbound sync packet can need a fourth length byte. */
public final class KryptonFrames {
    private static final int MAX_LENGTH = 8 << 20;

    // Optional mods are absent from the compile classpath. FNP shipped under two package names.
    private static final List<String> EXTENDED_WRITERS = Arrays.asList(
            "me.steinborn.krypton.mod.shared.network.pipeline.MinecraftVarintPrepender",
            "one.pkg.kreno.shared.network.pipeline.MinecraftVarintPrepender",
            "one.pkg.kfnp.shared.network.pipeline.MinecraftVarintPrepender",
            "one.pkg.mod.krypton_fnp.shared.network.pipeline.MinecraftVarintPrepender");

    private KryptonFrames() {}

    /** Return true when the splitter must wait for more data or a complete frame was emitted. */
    public static boolean tryDecode(Channel channel, ByteBuf in, List<Object> out, Predicate<String> loaded) {
        int start = in.readerIndex();
        if (!in.isReadable(3) || (in.getUnsignedMedium(start) & 0x808080) != 0x808080) return false;
        if (!channel.isActive() || !KeelSession.active(channel)) return false;
        ConnectionMetrics metrics = ConnectionMetrics.of(channel);
        if (metrics == null || metrics.server() || !affected(channel, loaded)) return false;

        // Some splitters consume three continuation bytes as a complete length on a short read.
        if (!in.isReadable(4)) return true;
        int high = in.getUnsignedByte(start + 3);
        int length = (in.getUnsignedByte(start) & 127) | ((in.getUnsignedByte(start + 1) & 127) << 7)
                | ((in.getUnsignedByte(start + 2) & 127) << 14) | (high << 21);
        if (high == 0 || length > MAX_LENGTH) {
            throw new CorruptedFrameException("Invalid Keel clientbound packet length: " + length);
        }
        if (in.isReadable(4 + length)) {
            in.skipBytes(4);
            out.add(in.readSlice(length).retain());
        }
        return true;
    }

    private static boolean affected(Channel channel, Predicate<String> loaded) {
        if (!loaded.test("krypton") && !loaded.test("kreno") && !loaded.test("krypton_fnp")
                && !loaded.test("pluto")) return false;
        if (loaded.test("packetfixer")) return true;
        // Recent Krypton, Reno and FNP can write full VarInts without Packet Fixer.
        ChannelHandler prepender = channel.pipeline().get("prepender");
        return prepender instanceof MessageToMessageEncoder && EXTENDED_WRITERS.contains(prepender.getClass().getName());
    }
}
