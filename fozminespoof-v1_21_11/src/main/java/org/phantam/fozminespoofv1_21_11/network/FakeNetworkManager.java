package org.phantam.fozminespoofv1_21_11.network;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;

import java.net.InetSocketAddress;

/**
 * Fake NetworkManager that provides a virtual connection for fake players in Minecraft 1.21.11.
 * Uses a named {@link FakeChannel} so ProtocolLib, PacketEvents, and ViaVersion skip Netty
 * pipeline injection, while keeping {@link #isConnected()} true until closed so
 * {@code PlayerList.placeNewPlayer()} completes cleanly.
 */
public class FakeNetworkManager extends Connection {

    private volatile boolean closed = false;

    public FakeNetworkManager() {
        super(PacketFlow.SERVERBOUND);

        this.channel = new FakeChannel();
        this.address = new InetSocketAddress("127.0.0.1", 25565);
        this.preparing = false;
    }

    @Override
    public boolean isConnected() {
        return !this.closed && this.channel != null;
    }

    @Override
    public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocol, T packetListener) {
        super.setupInboundProtocol(protocol, packetListener);
        if (this.channel instanceof EmbeddedChannel embedded) {
            embedded.releaseOutbound();
        }
    }

    @Override
    public void send(Packet<?> packet) {
        // No-op: block outgoing packet transmission
    }

    @Override
    public void send(Packet<?> packet, ChannelFutureListener listener) {
        completeListener(listener);
    }

    @Override
    public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
        completeListener(listener);
    }

    @Override
    public void flushChannel() {
        // No-op: no live socket to flush
    }

    private void completeListener(ChannelFutureListener listener) {
        if (listener != null) {
            try {
                listener.operationComplete(this.channel.newSucceededFuture());
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void disconnect(Component reason) {
        closeFakeChannel();
    }

    @Override
    public void disconnect(DisconnectionDetails disconnectionDetails) {
        closeFakeChannel();
    }

    public void closeFakeChannel() {
        this.closed = true;
        if (this.channel instanceof EmbeddedChannel embedded) {
            try {
                embedded.finishAndReleaseAll();
            } catch (Exception ignored) {
            }
        } else if (this.channel != null && !this.channel.closeFuture().isDone()) {
            try {
                this.channel.close();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void tick() {
        // No tick logic needed
    }

    @Override
    public void handleDisconnection() {
        // No disconnection logic needed
    }
}
