package dev.keel.netty;

import dev.keel.core.config.KeelConfig;
import dev.keel.core.log.KeelLog;
import dev.keel.core.nativeio.NativeLibrary;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.DefaultChannelPromise;
import io.netty.channel.EventLoop;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.ClosedChannelException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Both candidates run on one event loop. Only the winner may initialize Minecraft. */
public final class FallbackConnector extends DefaultChannelPromise {
    private final QuicChannel quic;
    private final Bootstrap bootstrap;
    private final InetSocketAddress remote;
    private volatile Channel selected;
    private ScheduledFuture<?> delay;
    private ChannelFuture tcp;
    private Throwable tcpFailure;
    private boolean quicFailed;
    private boolean claimed;

    private FallbackConnector(QuicChannel quic, EventLoop loop, Bootstrap bootstrap, InetSocketAddress remote) {
        super(quic, loop);
        this.quic = quic;
        this.bootstrap = bootstrap;
        this.remote = remote;
        selected = quic;
        addListener(result -> {
            if (delay == null) {
                return; // Cancelled by the event loop before start ran.
            }
            delay.cancel(false);
            if (!result.isSuccess()) {
                quic.close();
                closeTcp();
            }
        });
    }

    @Override
    public Channel channel() {
        return selected;
    }

    public static ChannelFuture connect(Bootstrap tcp, InetAddress host, int port, KeelConfig settings) {
        if (!settings.quicEnabled() || !NativeLibrary.isAvailable()) {
            return tcp.connect(host, port);
        }
        EventLoop loop = tcp.config().group().next();
        int udpPort = settings.quicPort() == 0 ? port : settings.quicPort();
        QuicChannel quic = QuicChannel.client(loop, new InetSocketAddress(host, udpPort), tcp.config().handler());
        FallbackConnector result = new FallbackConnector(quic, loop, tcp.clone(loop), new InetSocketAddress(host, port));
        loop.execute(() -> result.start(loop, settings));
        return result;
    }

    private void start(EventLoop loop, KeelConfig settings) {
        if (isCancelled()) {
            loop.register(quic).addListener(done -> quic.close());
            return;
        }
        delay = loop.schedule(this::startTcp, settings.tcpDelayMillis(), TimeUnit.MILLISECONDS);
        quic.start(settings, () -> claim(quic)).addListener(attempt -> {
            if (isDone() || selected != quic) {
                return;
            }
            if (attempt.isSuccess()) {
                trySuccess();
            } else if (claimed) {
                tryFailure(attempt.cause());
            } else {
                KeelLog.debug("QUIC unavailable: " + attempt.cause());
                quicFailed = true;
                if (tcpFailure != null) {
                    tryFailure(tcpFailure);
                } else {
                    startTcp();
                }
            }
        });
    }

    private boolean claim(Channel winner) {
        if (claimed || isDone() || !setUncancellable()) {
            return false;
        }
        claimed = true;
        selected = winner;
        delay.cancel(false);
        if (winner == quic) {
            closeTcp();
        } else {
            quic.close();
        }
        return true;
    }

    private void closeTcp() {
        if (tcp != null) {
            tcp.channel().close();
        }
    }

    private void startTcp() {
        if (tcp != null || tcpFailure != null || claimed || isDone()) {
            return;
        }
        delay.cancel(false);
        try {
            // The TCP connect promise can complete before channelActive. Gate the
            // event itself so the game never sees an active losing socket.
            tcp = bootstrap.clone().handler(new ChannelInboundHandlerAdapter() {
                @Override public void channelActive(ChannelHandlerContext ctx) {
                    Channel channel = ctx.channel();
                    if (!claim(channel)) {
                        ctx.close();
                        return;
                    }
                    try {
                        channel.pipeline().addLast(bootstrap.config().handler());
                        ctx.pipeline().remove(this);
                        if (channel.isActive()) {
                            channel.pipeline().fireChannelActive();
                            trySuccess();
                        } else {
                            tryFailure(new ClosedChannelException());
                        }
                    } catch (RuntimeException e) {
                        tryFailure(e);
                    }
                }
            }).connect(remote);
            tcp.addListener(done -> {
                if (!done.isSuccess()) {
                    tcpFailed(done.cause());
                }
            });
        } catch (RuntimeException e) {
            tcpFailed(e);
        }
    }

    private void tcpFailed(Throwable cause) {
        if (!claimed && !isDone()) {
            tcpFailure = cause;
            if (quicFailed) {
                tryFailure(cause);
            }
        }
    }
}
