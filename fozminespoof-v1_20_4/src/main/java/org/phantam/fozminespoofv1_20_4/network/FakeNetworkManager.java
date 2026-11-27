package org.phantam.fozminespoofv1_20_4.network;

import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;

import java.net.InetSocketAddress;

/**
 * Fake NetworkManager that provides a virtual connection for fake players in Minecraft 1.20.4.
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

        this.channel.attr(Connection.ATTRIBUTE_SERVERBOUND_PROTOCOL)
                .set(ConnectionProtocol.PLAY.codec(PacketFlow.SERVERBOUND));
        this.channel.attr(Connection.ATTRIBUTE_CLIENTBOUND_PROTOCOL)
                .set(ConnectionProtocol.PLAY.codec(PacketFlow.CLIENTBOUND));
    }

    @Override
    public boolean isConnected() {
        return !this.closed && this.channel != null;
    }

    @Override
    public void send(Packet<?> packet) {
        // No-op: block all outbound packet sending
    }

    @Override
    public void send(Packet<?> packet, PacketSendListener listener) {
        completeListener(listener);
    }

    @Override
    public void send(Packet<?> packet, PacketSendListener listener, boolean flush) {
        completeListener(listener);
    }

    @Override
    public void flushChannel() {
        // No-op: no live socket to flush
    }

    private void completeListener(PacketSendListener listener) {
        if (listener != null) {
            try {
                listener.onSuccess();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void disconnect(Component reason) {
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
