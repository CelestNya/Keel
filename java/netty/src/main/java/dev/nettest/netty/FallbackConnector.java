package dev.nettest.netty;

import dev.nettest.core.config.NetTestConfig;
import dev.nettest.core.log.NetTestLog;
import dev.nettest.core.nativeio.NativeLibrary;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.DefaultChannelPromise;
import io.netty.channel.EventLoop;

import java.net.InetAddress;
import java.net.InetSocketAddress;

/** One cancellable connect future spanning QUIC negotiation and an optional vanilla TCP attempt. */
public final class FallbackConnector extends DefaultChannelPromise {
    private volatile Channel selected;

    private FallbackConnector(QuicChannel quic, EventLoop loop) {
        super(quic, loop);
        selected = quic;
        addListener(result -> {
            if (result.isCancelled()) {
                selected.close();
            }
        });
    }

    @Override
    public Channel channel() {
        return selected;
    }

    public static ChannelFuture connect(Bootstrap tcp, InetAddress host, int port, NetTestConfig settings) {
        if (!settings.quicEnabled() || !NativeLibrary.isAvailable()) {
            return tcp.connect(host, port);
        }
        EventLoop loop = tcp.config().group().next();
        int udpPort = settings.quicPort() == 0 ? port : settings.quicPort();
        QuicChannel quic = QuicChannel.client(loop, new InetSocketAddress(host, udpPort), tcp.config().handler());
        FallbackConnector result = new FallbackConnector(quic, loop);
        loop.execute(() -> quic.start(settings).addListener(attempt -> {
            if (result.isCancelled()) {
                quic.close();
            } else if (attempt.isSuccess()) {
                result.trySuccess();
            } else if (quic.initializerStarted()) {
                // Never attach the same game connection to a second pipeline.
                result.tryFailure(attempt.cause());
            } else {
                NetTestLog.debug("QUIC unavailable, trying TCP: " + attempt.cause());
                try {
                    ChannelFuture fallback = tcp.connect(host, port);
                    result.selected = fallback.channel();
                    fallback.addListener(done -> {
                        if (done.isSuccess()) {
                            result.trySuccess();
                        } else {
                            result.tryFailure(done.cause());
                        }
                    });
                } catch (RuntimeException e) {
                    result.tryFailure(e);
                }
            }
        }));
        return result;
    }
}
