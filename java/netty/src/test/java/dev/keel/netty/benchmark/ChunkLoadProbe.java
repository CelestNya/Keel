package dev.keel.netty.benchmark;

import dev.keel.core.config.KeelConfig;
import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.QuicStats;
import dev.keel.netty.FallbackConnector;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.KeelSession;
import dev.keel.netty.TcpLogin;
import dev.keel.netty.QuicChannel;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.chunk.ChunkStats;
import dev.keel.netty.chunk.storage.TerrainStore;
import dev.keel.netty.play.PlayCompression;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.protobuf.ProtobufVarint32FrameDecoder;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;

/** Local offline 1.21.1 (protocol 767) client for the opt-in chunk loading benchmark. */
public final class ChunkLoadProbe extends SimpleChannelInboundHandler<ByteBuf> {
    private enum Phase { LOGIN, CONFIGURATION, PLAY }

    private static final boolean VANILLA = Boolean.getBoolean("keel.probe.vanilla");
    private static final boolean TCP = Boolean.getBoolean("keel.probe.tcp");
    private static final boolean ACTIONS = Boolean.getBoolean("keel.probe.actions");
    private static final String CACHE_DIR = System.getProperty("keel.probe.cacheDir");
    private static final boolean FLIGHT = Boolean.getBoolean("keel.probe.flight");
    private static final int PLAY_SECONDS = Integer.getInteger("keel.probe.playSeconds", 0);
    private final VanillaProbeCodec tcp = VANILLA ? new VanillaProbeCodec() : null;
    private final PlayWindow window = new PlayWindow(PLAY_SECONDS);
    private final FlightRoute route = FLIGHT ? new FlightRoute() : null;
    private final int target;
    private final String name;
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private final CompletableFuture<Void> release;
    private final ChunkProgress progress = new ChunkProgress();
    private final Map<Long, Long> positions = new TreeMap<>();
    private final CompletableFuture<String> result = new CompletableFuture<>();
    private final ArrayDeque<Long> outstanding = new ArrayDeque<>();
    private final List<Long> replies = new ArrayList<>();
    private final List<Long> actions = new ArrayList<>();
    private final List<Long> acknowledgements = new ArrayList<>();
    private final int port;
    private Phase phase = Phase.LOGIN;
    private int sent;
    private int chunks;
    private long chunkBytes;
    private long start;
    private long elapsed;

    private ChunkLoadProbe(int port, int target, String name, CompletableFuture<Void> release) {
        if (target < 1) {
            throw new IllegalArgumentException("Expected a positive chunk count");
        }
        this.target = target;
        this.name = name;
        this.release = release;
        result.whenComplete((ignored, error) -> {
            if (error != null) {
                ready.completeExceptionally(error);
            }
        });
        this.port = port;
    }

    public static void main(String[] args) throws Exception {
        int rounds = Integer.getInteger("keel.probe.rounds", 1);
        if (rounds < 1 || rounds > 1000) throw new IllegalArgumentException("Expected 1 to 1000 rounds");
        try (ServerSample sample = ServerSample.connect()) {
            for (int round = 1; round <= rounds; round++) {
                run(args, sample);
                if (rounds > 1) {
                    // Let the server tick process disconnects before reusing player names.
                    Thread.sleep(1000);
                    ServerSample.afterDisconnect(round, sample);
                }
            }
        }
    }

    private static void run(String[] args, ServerSample sample) throws Exception {
        if (TCP && (VANILLA || PLAY_SECONDS != 0)) throw new IllegalArgumentException("Invalid TCP probe mode");
        if (VANILLA && (CACHE_DIR != null || args.length > 2)) {
            throw new IllegalArgumentException("Vanilla mode takes no Keel cache or configuration");
        }
        if (!VANILLA && !NativeLibrary.load(NativeLibrary.defaultCacheDir())) {
            throw new IllegalStateException(NativeLibrary.failure());
        }
        int port = Integer.parseInt(args[0]);
        int secondPort = Integer.parseInt(System.getProperty("keel.probe.secondPort", args[0]));
        int target = Integer.parseInt(args[1]);
        int players = Integer.parseInt(System.getProperty("keel.probe.players", "1"));
        if (players < 1 || players > 64) {
            throw new IllegalArgumentException("Expected 1 to 64 players");
        }
        if (CACHE_DIR != null && players != 1) {
            throw new IllegalArgumentException("Use a single player for cross-login measurements");
        }
        if (FLIGHT && (VANILLA || TCP || players != 1 || PLAY_SECONDS != 0)) {
            throw new IllegalArgumentException("Flight requires one QUIC player without a play window");
        }
        KeelConfig config = KeelConfig.DEFAULTS;
        if (args.length > 2) {
            Path file = Paths.get(args[2]);
            if (!Files.isRegularFile(file)) {
                throw new IllegalArgumentException("Missing probe configuration " + file);
            }
            config = KeelConfig.load(file);
            if (!config.quicEnabled() || (config.quicPort() != 0
                    && (config.quicPort() != port || secondPort != port))) {
                throw new IllegalArgumentException("Probe requires QUIC on the specified proxy port");
            }
            if (!config.congestion().matches("(?i)cubic|bbr|newreno")) {
                throw new IllegalArgumentException("Unknown congestion controller " + config.congestion());
            }
        }
        String alternate = System.getProperty("keel.probe.secondConfig");
        KeelConfig second = config;
        if (alternate != null) {
            if (VANILLA || players < 2 || !Files.isRegularFile(Paths.get(alternate))) {
                throw new IllegalArgumentException("Expected a second Keel configuration for even players");
            }
            second = KeelConfig.load(Paths.get(alternate));
            if (!second.quicEnabled() || (second.quicPort() != 0 && second.quicPort() != secondPort)) {
                throw new IllegalArgumentException("Second configuration must use QUIC on the probe port");
            }
        }
        if (PLAY_SECONDS < 0 || PLAY_SECONDS > 600 || (PLAY_SECONDS > 0 && VANILLA)) {
            throw new IllegalArgumentException("Play window requires QUIC and 1–600 seconds");
        }
        NioEventLoopGroup group = new NioEventLoopGroup(Math.min(players, 4));
        List<ChunkLoadProbe> probes = new ArrayList<>();
        List<ChannelFuture> connections = new ArrayList<>();
        CompletableFuture<Void> release = new CompletableFuture<>();
        try {
            for (int i = 1; i <= players; i++) {
                String name = players == 1 ? "KeelProbe" : "KeelProbe" + i;
                ChunkLoadProbe probe = new ChunkLoadProbe(i % 2 == 0 ? secondPort : port, target, name, release);
                probes.add(probe);
                connections.add(probe.connect(group, i % 2 == 0 ? second : config));
            }
            for (ChannelFuture connection : connections) {
                connection.sync();
            }
            // Hold the configuration ACK until everyone can enter play together.
            CompletableFuture.allOf(probes.stream().map(p -> p.ready).toArray(CompletableFuture[]::new))
                    .get(30, TimeUnit.SECONDS);
            if (sample != null) sample.start();
            release.complete(null);
            CompletableFuture.allOf(probes.stream().map(p -> p.result).toArray(CompletableFuture[]::new))
                    .get(90, TimeUnit.SECONDS);
            if (sample != null) sample.report();
            if (PLAY_SECONDS > 0) {
                for (ChunkLoadProbe probe : probes) {
                    probe.window.arm();
                }
                CompletableFuture.allOf(probes.stream().map(p -> p.window.result).toArray(CompletableFuture[]::new))
                        .get(PLAY_SECONDS + 30, TimeUnit.SECONDS);
            }
            for (int i = 0; i < probes.size(); i++) {
                ChunkLoadProbe probe = probes.get(i);
                KeelConfig settings = i % 2 == 0 ? config : second;
                System.out.println("player=" + probe.name + " controller=" + (VANILLA ? "vanilla" : TCP ? "keel_tcp" : settings.congestion())
                        + " " + probe.result.join());
                if (PLAY_SECONDS > 0) {
                    System.out.println("player=" + probe.name + " " + probe.window.result.join());
                }
            }
            if (players > 1) {
                ChunkProgress.report(probes.stream().map(p -> p.progress).toArray(ChunkProgress[]::new));
            }
        } finally {
            for (ChannelFuture connection : connections) {
                connection.channel().close();
            }
            group.shutdownGracefully(0, 2, TimeUnit.SECONDS).sync();
        }
        if (CACHE_DIR != null) {
            // The store's daemon worker saves on close. Queue a read behind
            // the save so a standalone probe cannot exit with a partial snapshot.
            CompletableFuture<Boolean> saved = new CompletableFuture<>();
            new TerrainStore(Paths.get(CACHE_DIR), probes.get(0).scope())
                    .load(entries -> saved.complete(!entries.isEmpty()));
            if (!saved.get(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("No replayable terrain snapshot");
            }
        }
    }

    private String scope() {
        return "probe:" + port + "/" + name;
    }

    private long received(Channel channel) {
        if (TCP) return ConnectionMetrics.of(channel).streamBytesReceived();
        return VANILLA ? tcp.received() : ((QuicChannel) channel).wireBytesReceived();
    }

    private ChannelFuture connect(NioEventLoopGroup group, KeelConfig config) throws Exception {
        Bootstrap bootstrap = new Bootstrap().group(group).channel(NioSocketChannel.class)
                .handler(new ChannelInitializer<Channel>() {
                    @Override protected void initChannel(Channel channel) {
                        if (VANILLA) {
                            channel.pipeline().addLast(tcp);
                        }
                        channel.pipeline().addLast("splitter", new ProtobufVarint32FrameDecoder());
                        if (TCP) {
                            ConnectionMetrics.install(channel, false);
                            // Probe writes already carry the Minecraft length prefix.
                            channel.pipeline().addLast("prepender", new ChannelOutboundHandlerAdapter());
                            TcpLogin.listen(channel, config);
                        }
                        ChunkCache.install(channel, false, "splitter");
                        PlayCompression.install(channel, false, "splitter");
                        channel.pipeline().addLast(ChunkLoadProbe.this);
                    }
                });
        if (TCP) {
            return FallbackConnector.connectTcp(bootstrap.option(ChannelOption.TCP_NODELAY, true),
                    InetAddress.getByName("127.0.0.1"), port, config);
        }
        if (VANILLA) {
            return bootstrap.option(ChannelOption.TCP_NODELAY, true).connect("127.0.0.1", port);
        }
        return FallbackConnector.connect(bootstrap, InetAddress.getByName("127.0.0.1"), port, config);
    }

    @Override public void channelActive(ChannelHandlerContext ctx) {
        if (!VANILLA && !TCP && (!(ctx.channel() instanceof QuicChannel) || ChunkCache.stats(ctx.channel()) == null)) {
            result.completeExceptionally(new IllegalStateException("Expected QUIC with chunk cache"));
            return;
        }
        ByteBuf handshake = packet(ctx, 0).writeByte(255).writeByte(5);
        string(handshake, "127.0.0.1");
        send(ctx, handshake.writeShort(port).writeByte(2));
        ByteBuf login = packet(ctx, 0);
        string(login, name);
        send(ctx, login.writeLong(1).writeLong(name.hashCode()));
    }

    @Override protected void channelRead0(ChannelHandlerContext ctx, ByteBuf packet) {
        int id = packet.readUnsignedByte();
        if (phase == Phase.LOGIN) {
            if (VANILLA && id == 4) {
                ByteBuf answer = packet(ctx, 2);
                byte next;
                do {
                    next = packet.readByte();
                    answer.writeByte(next);
                } while (next < 0);
                send(ctx, answer.writeBoolean(false));
                return;
            }
            if (VANILLA && id == 3) {
                tcp.enable(ctx, packet);
                return;
            }
            if (id != 2 || (VANILLA && !tcp.compressed())) {
                throw new IllegalStateException("Expected offline login success");
            }
            if (TCP && !KeelSession.active(ctx.channel())) throw new IllegalStateException("Expected Keel TCP");
            if (CACHE_DIR != null) {
                ChunkCache.startPersistence(ctx.channel(), Paths.get(CACHE_DIR), scope());
            }
            send(ctx, packet(ctx, 3));
            ByteBuf settings = packet(ctx, 0);
            string(settings, "en_us");
            send(ctx, settings.writeByte(7).writeByte(0).writeBoolean(true).writeByte(127)
                    .writeByte(1).writeBoolean(false).writeBoolean(true));
            phase = Phase.CONFIGURATION;
        } else if (phase == Phase.CONFIGURATION) {
            if (id == 14) { // No known registry packs.
                send(ctx, packet(ctx, 7).writeByte(0));
            } else if (id == 3) {
                release.thenRunAsync(() -> {
                    phase = Phase.PLAY;
                    send(ctx, packet(ctx, 3));
                }, ctx.executor());
                ready.complete(null);
            }
        } else {
            if (PLAY_SECONDS > 0) {
                window.observe((QuicChannel) ctx.channel(), id, packet);
            }
            play(ctx, id, packet);
        }
    }

    private void play(ChannelHandlerContext ctx, int id, ByteBuf data) {
        switch (id) {
            case 5: // Cumulative block change acknowledgement. Probe sequences fit one byte.
                if (ACTIONS) {
                    int sequence = data.readUnsignedByte();
                    if (sequence > actions.size()) throw new IllegalStateException("Unexpected action ACK");
                    long now = System.nanoTime();
                    while (acknowledgements.size() < sequence) {
                        acknowledgements.add(now - actions.get(acknowledgements.size()));
                    }
                    finish(ctx);
                }
                break;
            case 64: // Player position, echo the teleport ID.
                if (route != null) {
                    if (start != 0) {
                        throw new IllegalStateException("Unexpected flight position correction");
                    }
                    route.position(data);
                }
                send(ctx, packet(ctx, 0).writeBytes(data.skipBytes(33)));
                if (route != null) {
                    move(ctx);
                }
                if (start == 0) {
                    start = System.nanoTime();
                    progress.start(start, received(ctx.channel()));
                    ping(ctx);
                }
                break;
            case 38: // Keep alive.
                send(ctx, packet(ctx, 24).writeLong(data.readLong()));
                break;
            case 12: // Batch finished. Request a fixed upper bound each tick.
                send(ctx, packet(ctx, 8).writeFloat(9));
                break;
            case 39: // Level chunk with light.
                CRC32 crc = new CRC32();
                crc.update(id);
                crc.update(data.nioBuffer());
                long position = data.getLong(data.readerIndex());
                Long previous = positions.get(position);
                if (previous != null && (route == null || elapsed == 0)) {
                    throw new IllegalStateException("Repeated chunk in static workload");
                }
                positions.put(position, previous == null ? crc.getValue() : 31 * previous + crc.getValue());
                chunks++;
                chunkBytes += 1L + data.readableBytes();
                if (chunks <= target) {
                    progress.received(System.nanoTime(), received(ctx.channel()));
                }
                if (chunks == target) {
                    elapsed = progress.end() - start;
                    finish(ctx);
                }
                break;
            case 54: // Pong response.
                long timestamp = data.readLong();
                if (outstanding.isEmpty() || outstanding.removeFirst() != timestamp) {
                    throw new IllegalStateException("Unexpected pong");
                }
                replies.add(System.nanoTime() - timestamp);
                finish(ctx);
                break;
            default:
                break;
        }
    }

    private void ping(ChannelHandlerContext ctx) {
        if (elapsed == 0 && ctx.channel().isActive()) {
            sent++;
            long timestamp = System.nanoTime();
            outstanding.addLast(timestamp);
            send(ctx, packet(ctx, 33).writeLong(timestamp));
            if (ACTIONS && sent % 2 == 0 && actions.size() < 127) {
                // STOP without START: exercise the vanilla sequence ACK without editing terrain.
                actions.add(System.nanoTime());
                send(ctx, packet(ctx, 36).writeByte(2).writeLong(0).writeByte(1).writeByte(actions.size()));
            }
            ctx.executor().schedule(() -> ping(ctx), 100, TimeUnit.MILLISECONDS);
        }
    }

    // Drain every outstanding ping so a delayed reply cannot disappear from the tail.
    private void finish(ChannelHandlerContext ctx) {
        if (elapsed == 0 || replies.size() != sent || acknowledgements.size() != actions.size() || result.isDone()) {
            return;
        }
        if (route != null) {
            route.start(ctx, () -> move(ctx), () -> report(ctx));
        } else {
            report(ctx);
        }
    }

    private void move(ChannelHandlerContext ctx) {
        ByteBuf packet = packet(ctx, 27);
        route.writePosition(packet);
        send(ctx, packet);
    }

    private void report(ChannelHandlerContext ctx) {
        ChunkStats stats = ChunkCache.stats(ctx.channel());
        if (start == 0 || sent == 0 || (!VANILLA && stats.packets() != chunks)) {
            throw new IllegalStateException("Incomplete chunk workload");
        }
        Collections.sort(replies);
        Collections.sort(acknowledgements);
        List<Long> coords = new ArrayList<>(positions.keySet());
        String transport = "";
        if (!VANILLA && !TCP) {
            QuicStats quic = ((QuicChannel) ctx.channel()).quicStats();
            transport = " udp_rx=" + quic.udpBytesReceived() + " udp_tx=" + quic.udpBytesSent();
        }
        if (!VANILLA) transport += " manifest=" + stats.manifestBytes() + " deltas=" + stats.deltas();
        if (ACTIONS) {
            if (actions.isEmpty()) throw new IllegalStateException("No action samples");
            transport += " actions=" + actions.size() + " ack95_ms=" + percentile(acknowledgements, 0.95);
        }
        long tx = VANILLA ? tcp.sent() : TCP ? ConnectionMetrics.of(ctx.channel()).streamBytesSent()
                : ((QuicChannel) ctx.channel()).wireBytesSent();
        result.complete("target=" + target + " load_ms=" + TimeUnit.NANOSECONDS.toMillis(elapsed)
                + " pings=" + sent + " p50_ms=" + percentile(replies, 0.50) + " p95_ms=" + percentile(replies, 0.95)
                + " max_ms=" + percentile(replies, 1.0)
                + " decoded=" + chunks + " distinct=" + positions.size() + " chunk_bytes=" + chunkBytes
                + " coords=" + coords.hashCode() + " disk=" + (VANILLA ? 0 : stats.persistentHits())
                + " content=" + new ArrayList<>(positions.values()).hashCode()
                + transport + " rx=" + received(ctx.channel()) + " tx=" + tx);
    }

    private static long percentile(List<Long> samples, double fraction) {
        return TimeUnit.NANOSECONDS.toMillis(samples.get((int) Math.ceil(samples.size() * fraction) - 1));
    }

    @Override public void channelInactive(ChannelHandlerContext ctx) {
        IllegalStateException cause = new IllegalStateException("Disconnected after " + positions.size() + " chunks");
        result.completeExceptionally(cause);
        window.result.completeExceptionally(cause);
    }

    @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        result.completeExceptionally(cause);
        window.result.completeExceptionally(cause);
        ctx.close();
    }

    private static void string(ByteBuf buffer, String ascii) {
        buffer.writeByte(ascii.length()).writeCharSequence(ascii, java.nio.charset.StandardCharsets.US_ASCII);
    }

    private ByteBuf packet(ChannelHandlerContext ctx, int id) {
        ByteBuf packet = ctx.alloc().buffer(64, 128).writeByte(0);
        if (VANILLA && tcp.compressed()) {
            packet.writeByte(0); // Every outbound probe payload is below the threshold.
        }
        return packet.writeByte(id);
    }

    private static void send(ChannelHandlerContext ctx, ByteBuf buffer) {
        // All outbound probe packets fit in a single-byte VarInt length.
        ctx.writeAndFlush(buffer.setByte(0, buffer.readableBytes() - 1));
    }
}
