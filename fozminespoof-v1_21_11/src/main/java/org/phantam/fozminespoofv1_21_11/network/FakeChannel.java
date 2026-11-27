package org.phantam.fozminespoofv1_21_11.network;

import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;

/**
 * Named Netty {@link EmbeddedChannel} for simulated fake players in Minecraft 1.21.11.
 *
 * <p>The exact simple class name {@code "FakeChannel"} satisfies PacketEvents'
 * {@code FakeChannelUtil.isFakeChannel(channel)} check. Returning {@code false} from
 * {@link #isActive()} prevents ProtocolLib from wrapping {@code Connection.channel} in
 * {@code NettyChannelProxy} or injecting into an empty pipeline, while returning
 * {@code false} from {@link #isOpen()} after construction prevents ViaVersion and
 * PacketEvents fallback hooks from treating this channel as a live TCP socket.
 */
public final class FakeChannel extends EmbeddedChannel {

    private final boolean initialized;

    public FakeChannel() {
        super();
        this.initialized = true;
    }

    @Override
    public boolean isOpen() {
        return !this.initialized && super.isOpen();
    }

    @Override
    public boolean isActive() {
        return false;
    }

    @Override
    public ChannelFuture write(Object msg) {
        ReferenceCountUtil.release(msg);
        return newSucceededFuture();
    }

    @Override
    public ChannelFuture write(Object msg, ChannelPromise promise) {
        ReferenceCountUtil.release(msg);
        if (promise != null && !promise.isVoid()) {
            promise.trySuccess();
        }
        return promise != null ? promise : newSucceededFuture();
    }

    @Override
    public ChannelFuture writeAndFlush(Object msg) {
        ReferenceCountUtil.release(msg);
        return newSucceededFuture();
    }

    @Override
    public ChannelFuture writeAndFlush(Object msg, ChannelPromise promise) {
        ReferenceCountUtil.release(msg);
        if (promise != null && !promise.isVoid()) {
            promise.trySuccess();
        }
        return promise != null ? promise : newSucceededFuture();
    }
}
