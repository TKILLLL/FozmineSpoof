package org.phantam.fozminespoofv26_3.network;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelPromise;
import io.papermc.paper.configuration.GlobalConfiguration;
import net.minecraft.network.DisconnectionDetails;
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

        manager.closeFakeChannel();
        assertFalse(manager.isConnected());
        assertTrue(channel.closeFuture().isDone());

        assertDoesNotThrow(manager::closeFakeChannel);
        assertTrue(channel.closeFuture().isDone());
    }

    @Test
    void disconnectComponentAndDisconnectionDetailsBothCloseChannel() {
        FakeNetworkManager manager1 = new FakeNetworkManager();
        Channel ch1 = manager1.channel;
        manager1.disconnect(Component.literal("kicked"));
        assertFalse(manager1.isConnected());
        assertTrue(ch1.closeFuture().isDone());

        FakeNetworkManager manager2 = new FakeNetworkManager();
        Channel ch2 = manager2.channel;
        manager2.disconnect(new DisconnectionDetails(Component.literal("kicked-details")));
        assertFalse(manager2.isConnected());
        assertTrue(ch2.closeFuture().isDone());
    }

    @Test
    void writeAndWriteAndFlushSucceedForSetupInboundProtocolAndReleaseByteBufs() {
        FakeNetworkManager manager = new FakeNetworkManager();
        Channel channel = manager.channel;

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

        manager.closeFakeChannel();
        assertTrue(channel.closeFuture().isDone());
    }

    @Test
    void sendCompletesListenerAndScheduledNettyTaskAndFlushChannelIsNoOp() {
        FakeNetworkManager manager = new FakeNetworkManager();
        AtomicBoolean listenerCalled = new AtomicBoolean(false);
        AtomicBoolean taskCalled = new AtomicBoolean(false);

        assertDoesNotThrow(manager::flushChannel);
        assertDoesNotThrow(() -> manager.send(null));
        manager.send(null, (ChannelFutureListener) future -> listenerCalled.set(future != null && future.isSuccess()));
        assertTrue(listenerCalled.get());

        manager.sendPacketAndScheduleNettyTask(null, true, () -> taskCalled.set(true));
        assertTrue(taskCalled.get());

        manager.closeFakeChannel();
    }
}
