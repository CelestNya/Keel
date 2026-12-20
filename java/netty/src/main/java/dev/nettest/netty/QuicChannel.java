package dev.nettest.netty;

import dev.nettest.core.config.NetTestConfig;
import dev.nettest.core.log.NetTestLog;
import dev.nettest.core.nativeio.NativeException;
import dev.nettest.core.nativeio.NativeSession;
import dev.nettest.core.nativeio.QuicConnection;
import dev.nettest.core.nativeio.QuicConnectionListener;
import dev.nettest.core.nativeio.QuicServer;
import dev.nettest.core.nativeio.QuicStats;
import io.netty.buffer.ByteBuf;
import io.netty.channel.AbstractChannel;
import io.netty.channel.ChannelConfig;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelMetadata;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelConfig;
import io.netty.channel.DefaultChannelPromise;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One ordered QUIC stream. The assigned event loop owns all session and pipeline state.
 * The game initializer runs only after the peer has accepted our NetTest hello.
 */
public final class QuicChannel extends AbstractChannel implements QuicConnectionListener {
    private static final ChannelMetadata METADATA = new ChannelMetadata(false);
    private static final int READ_LIMIT = 16 << 20;
    private final ChannelConfig config = new DefaultChannelConfig(this);
    private final EventLoop loop;
    private final InetSocketAddress remote;
    private final InetSocketAddress local;
    private final ChannelHandler initializer;
    private final ChannelPromise ready;
    private final AtomicInteger queued = new AtomicInteger();
    private volatile boolean open = true;
    private volatile boolean active;
    private volatile QuicConnection connection;
    private volatile long wireBytesSent;
    private volatile long wireBytesReceived;
    private NativeSession session;
    private ScheduledFuture<?> timeout;
    private boolean manualRead;
    private boolean initializerStarted;
    private boolean overflow;

    private QuicChannel(EventLoop loop, InetSocketAddress remote, InetSocketAddress local, ChannelHandler initializer) {
        super(null);
        this.loop = loop;
        this.remote = remote;
        this.local = local;
        this.initializer = initializer;
        this.ready = new DefaultChannelPromise(this, loop);
    }

    /** Register accepted streams on the same child event loops as TCP clients. */
    public static QuicServer.Acceptor acceptor(EventLoopGroup group, InetSocketAddress local, ChannelHandler initializer) {
        return (connection, host, port) -> {
            EventLoop loop = group.next();
            if (loop.isShuttingDown()) {
                return null;
            }
            QuicChannel channel = new QuicChannel(loop, new InetSocketAddress(host, port), local, initializer);
            channel.connection = connection;
            try {
                loop.execute(() -> channel.start(null));
                return channel;
            } catch (RejectedExecutionException e) {
                return null; // Native code still owns the handle when acceptance fails.
            }
        };
    }

    static QuicChannel client(EventLoop loop, InetSocketAddress remote, ChannelHandler initializer) {
        return new QuicChannel(loop, remote, null, initializer);
    }

    ChannelPromise start(NetTestConfig settings) {
        boolean server = settings == null;
        try {
            loop.register(this).syncUninterruptibly();
            int deadline = server ? 10000 : settings.quicTimeoutMillis();
            timeout = loop.schedule(() -> fail(new IOException("NetTest handshake timeout")), deadline,
                    TimeUnit.MILLISECONDS);
            // Minecraft still owns compression and encryption. Reject compressed outer frames.
            session = server ? NativeSession.server(NativeSession.ALGORITHM_IDENTITY, 0, 0, 0)
                    : NativeSession.client(NativeSession.ALGORITHM_IDENTITY, 0, 0, 0);
            if (!server) {
                connection = QuicConnection.connect(remote, settings.congestion(), deadline, this);
                sendWire(session.pendingWire());
            }
        } catch (Exception e) {
            fail(e);
        }
        return ready;
    }

    @Override
    public void onConnected() {
        // Opening the QUIC stream alone does not imply a compatible server.
    }

    @Override
    public void onData(ByteBuffer data) {
        if (!open || overflow) {
            return;
        }
        // JNI lends the buffer only for this callback. Bound both bytes and task count.
        int cost = Math.max(data.remaining(), 256);
        int pending = queued.addAndGet(cost);
        if (pending > READ_LIMIT) {
            overflow = true;
            onClosed("QUIC receive queue full");
            return;
        }
        ByteBuf copy = alloc().directBuffer(data.remaining()).writeBytes(data);
        try {
            loop.execute(() -> {
                try {
                    if (open) {
                        receive(copy);
                    }
                } catch (Exception e) {
                    fail(e);
                } finally {
                    copy.release();
                    queued.addAndGet(-cost);
                }
            });
        } catch (RejectedExecutionException e) {
            copy.release();
        }
    }

    @Override
    public void onClosed(String reason) {
        if (open) {
            try {
                loop.execute(() -> fail(new IOException(reason)));
            } catch (RejectedExecutionException ignored) {
                // The event loop is already shutting down.
            }
        }
    }

    private void receive(ByteBuf bytes) throws IOException {
        wireBytesReceived += bytes.readableBytes();
        int count;
        try {
            count = session.read(bytes.nioBuffer(), 0, bytes.readableBytes());
        } finally {
            if (!active) {
                sendWire(session.pendingWire());
            }
        }
        if (!active && session.peerAccepted()) {
            timeout.cancel(false);
            initializerStarted = true;
            pipeline().addLast(initializer);
            if (!open) {
                return;
            }
            active = true;
            pipeline().fireChannelActive();
            NetTestLog.info("QUIC " + (local == null ? "connected to " : "accepted from ") + remote);
            ready.trySuccess();
            // fireChannelActive starts the first read, including any bytes following the hello.
            return;
        }
        if (count > READ_LIMIT) {
            throw new IOException("QUIC paused read limit exceeded");
        }
        if (open && active && (config.isAutoRead() || manualRead)) {
            deliver(count);
        }
    }

    private void deliver(int count) throws NativeException {
        if (count == 0) {
            return;
        }
        manualRead = false;
        ByteBuf data = alloc().directBuffer(count);
        try {
            data.writerIndex(session.drainApp(data.nioBuffer(0, count), 0, count));
        } catch (Exception e) {
            data.release();
            throw e;
        }
        pipeline().fireChannelRead(data);
        pipeline().fireChannelReadComplete();
    }

    @Override
    protected void doBeginRead() throws NativeException {
        if (!config.isAutoRead()) {
            manualRead = true;
        }
        if (active) {
            deliver(session.pendingApp());
        }
    }

    @Override
    protected void doWrite(ChannelOutboundBuffer out) throws Exception {
        while (out.current() != null) {
            ByteBuf data = (ByteBuf) out.current();
            int length = data.readableBytes();
            if (length > 0) {
                if (data.isDirect() && data.nioBufferCount() == 1) {
                    sendWire(session.write(data.nioBuffer(), 0, length));
                } else {
                    ByteBuf copy = alloc().directBuffer(length);
                    try {
                        copy.writeBytes(data, data.readerIndex(), length);
                        sendWire(session.write(copy.nioBuffer(), 0, length));
                    } finally {
                        copy.release();
                    }
                }
            }
            out.remove();
        }
    }

    private void sendWire(int count) throws NativeException {
        if (count > 0) {
            ByteBuf wire = alloc().directBuffer(count);
            try {
                ByteBuffer buffer = wire.nioBuffer(0, count);
                session.drainWire(buffer, 0, count);
                connection.send(buffer);
                wireBytesSent += count;
            } finally {
                wire.release();
            }
        }
    }

    /** QUIC transport statistics, or {@code null} before the handshake and after close. Thread-safe. */
    public QuicStats quicStats() {
        QuicConnection current = connection;
        try {
            return current == null ? null : current.stats();
        } catch (NativeException e) {
            return null;
        }
    }

    /** NetTest stream bytes handed to QUIC, including frame headers and the handshake. */
    public long wireBytesSent() {
        return wireBytesSent;
    }

    /** NetTest stream bytes received from QUIC, including frame headers and the handshake. */
    public long wireBytesReceived() {
        return wireBytesReceived;
    }

    boolean initializerStarted() {
        return initializerStarted;
    }

    private void fail(Exception cause) {
        ready.tryFailure(cause);
        if (open) {
            NetTestLog.debug("QUIC " + remote + " closed: " + cause);
            close();
        }
    }

    @Override
    protected void doClose() throws NativeException {
        open = false;
        active = false;
        if (!ready.isDone()) {
            ready.tryFailure(new ClosedChannelException());
        }
        if (timeout != null) {
            timeout.cancel(false);
        }
        if (session != null) {
            session.close();
        }
        if (connection != null) {
            connection.close();
        }
    }

    @Override protected AbstractUnsafe newUnsafe() {
        return new AbstractUnsafe() {
            @Override
            public void connect(SocketAddress remote, SocketAddress local, ChannelPromise promise) {
                promise.tryFailure(new UnsupportedOperationException("already attached to a QUIC stream"));
            }
        };
    }

    @Override public boolean isOpen() { return open; }
    @Override public boolean isActive() { return active; }
    @Override public ChannelConfig config() { return config; }
    @Override public ChannelMetadata metadata() { return METADATA; }
    @Override protected boolean isCompatible(EventLoop eventLoop) { return eventLoop == loop; }
    @Override protected SocketAddress localAddress0() { return local; }
    @Override protected SocketAddress remoteAddress0() { return remote; }
    @Override protected void doBind(SocketAddress address) { throw new UnsupportedOperationException(); }
    @Override protected void doDisconnect() throws NativeException { doClose(); }
}
