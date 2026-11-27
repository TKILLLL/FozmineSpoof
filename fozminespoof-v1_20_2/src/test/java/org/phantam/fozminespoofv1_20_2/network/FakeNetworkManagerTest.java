package org.phantam.fozminespoofv1_20_2.network;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelPromise;
import io.papermc.paper.configuration.GlobalConfiguration;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class FakeNetworkManagerTest {

    @BeforeAll
    static void initPaperGlobalConfig() throws Exception {
        if (GlobalConfiguration.get() == null) {
            GlobalConfiguration config = new GlobalConfiguration();
            config.misc = config.new Misc();
            config.packetLimiter = config.new PacketLimiter();
            Field instanceField = GlobalConfiguration.class.getDeclaredField("instance");
            instanceField.setAccessible(true);
            instanceField.set(null, config);
        }
    }

    @Test
    void fakeChannelSatisfiesProtocolLibPacketEventsAndViaVersionContracts() {
        FakeNetworkManager manager = new FakeNetworkManager();
        Channel channel = manager.channel;

        assertNotNull(channel);
        assertEquals("FakeChannel", channel.getClass().getSimpleName());
        assertTrue(channel.isRegistered());
        assertFalse(channel.isOpen());
        assertFalse(channel.isActive());
        assertFalse(channel.closeFuture().isDone());
        assertTrue(manager.isConnected());

        assertEquals(
                ConnectionProtocol.PLAY,
                channel.attr(Connection.ATTRIBUTE_SERVERBOUND_PROTOCOL).get().protocol()
        );
        assertEquals(
                ConnectionProtocol.PLAY,
                channel.attr(Connection.ATTRIBUTE_CLIENTBOUND_PROTOCOL).get().protocol()
        );

        manager.closeFakeChannel();
        assertFalse(manager.isConnected());
        assertTrue(channel.closeFuture().isDone());

        // Idempotent second close
        assertDoesNotThrow(manager::closeFakeChannel);
        assertTrue(channel.closeFuture().isDone());
    }

    @Test
    void disconnectClosesChannelAndCompletesCloseFuture() {
        FakeNetworkManager manager = new FakeNetworkManager();
        Channel channel = manager.channel;

        assertTrue(manager.isConnected());
        assertFalse(channel.closeFuture().isDone());

        manager.disconnect(Component.literal("kicked"));

        assertFalse(manager.isConnected());
        assertTrue(channel.closeFuture().isDone());
    }

    @Test
    void writeAndWriteAndFlushSucceedAndReleaseByteBufsWithoutLeak() {
        FakeChannel channel = new FakeChannel();

        ChannelFuture objWrite = channel.write(new Object());
        assertTrue(objWrite.isSuccess());

        ChannelFuture objWriteAndFlush = channel.writeAndFlush(new Object());
        assertTrue(objWriteAndFlush.isSuccess());

        ByteBuf buf1 = Unpooled.buffer(8);
        assertEquals(1, buf1.refCnt());
        assertDoesNotThrow(() -> channel.writeAndFlush(buf1, channel.voidPromise()));
        assertEquals(0, buf1.refCnt());

        ByteBuf buf2 = Unpooled.buffer(8);
        assertDoesNotThrow(() -> channel.write(buf2, channel.voidPromise()));
        assertEquals(0, buf2.refCnt());

        ByteBuf buf3 = Unpooled.buffer(8);
        ChannelPromise promise = channel.newPromise();
        ChannelFuture returned = channel.writeAndFlush(buf3, promise);
        assertSame(promise, returned);
        assertTrue(promise.isSuccess());
        assertEquals(0, buf3.refCnt());

        channel.finishAndReleaseAll();
        assertTrue(channel.closeFuture().isDone());
    }

    @Test
    void sendCompletesListenerAndFlushChannelIsNoOp() {
        FakeNetworkManager manager = new FakeNetworkManager();
        AtomicBoolean completed = new AtomicBoolean(false);

        assertDoesNotThrow(manager::flushChannel);
        assertDoesNotThrow(() -> manager.send(null));
        manager.send(null, PacketSendListener.thenRun(() -> completed.set(true)));
        assertTrue(completed.get());

        manager.closeFakeChannel();
    }
}
