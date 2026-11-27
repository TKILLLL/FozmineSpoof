package org.phantam.fozminespoofv1_19_4.network;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddPlayerPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;

import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/**
 * Broadcasts packets to all real players to show, update, or hide a fake player in 1.19.4.
 * Excludes simulated fake player connections to prevent recursive packet loops.
 */
public class FakePlayerPacketSender {

    private final PlayerList playerList;

    public FakePlayerPacketSender(PlayerList playerList) {
        this.playerList = playerList;
    }

    public void sendSpawnPackets(ServerPlayer fakePlayer, String name, boolean hideTab) {
        ClientboundPlayerInfoUpdatePacket tabPacket = buildPlayerInfoPacket(fakePlayer, !hideTab);
        broadcastExcept(fakePlayer.getUUID(), tabPacket);

        ClientboundAddPlayerPacket spawnPacket = new ClientboundAddPlayerPacket(fakePlayer);
        ClientboundRotateHeadPacket headPacket = new ClientboundRotateHeadPacket(
                fakePlayer,
                (byte) (fakePlayer.getYRot() * 256.0F / 360.0F)
        );

        ServerLevel targetLevel = fakePlayer.getLevel();
        broadcastInLevelExcept(targetLevel, fakePlayer.getUUID(), spawnPacket);
        broadcastInLevelExcept(targetLevel, fakePlayer.getUUID(), headPacket);
    }

    private ClientboundPlayerInfoUpdatePacket buildPlayerInfoPacket(ServerPlayer fakePlayer, boolean listed) {
        if (listed) {
            return ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(fakePlayer));
        }

        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            EnumSet<ClientboundPlayerInfoUpdatePacket.Action> actions = EnumSet.of(
                    ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                    ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
                    ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
                    ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
                    ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME
            );
            buf.writeEnumSet(actions, ClientboundPlayerInfoUpdatePacket.Action.class);
            buf.writeVarInt(1);
            buf.writeUUID(fakePlayer.getUUID());
            buf.writeUtf(fakePlayer.getGameProfile().getName(), 16);
            buf.writeGameProfileProperties(fakePlayer.getGameProfile().getProperties());
            buf.writeVarInt(fakePlayer.gameMode.getGameModeForPlayer().getId());
            buf.writeBoolean(false);
            buf.writeVarInt(fakePlayer.latency);
            buf.writeNullable(fakePlayer.getTabListDisplayName(), FriendlyByteBuf::writeComponent);
            return new ClientboundPlayerInfoUpdatePacket(buf);
        } finally {
            buf.release();
        }
    }

    public void sendLatencyPacket(UUID excludedUuid, ClientboundPlayerInfoUpdatePacket packet) {
        broadcastExcept(excludedUuid, packet);
    }

    public void sendDespawnPackets(UUID uuid, int entityId) {
        ClientboundRemoveEntitiesPacket destroyPacket = new ClientboundRemoveEntitiesPacket(entityId);
        ClientboundPlayerInfoRemovePacket removeTabPacket = new ClientboundPlayerInfoRemovePacket(List.of(uuid));

        broadcastExcept(uuid, destroyPacket);
        broadcastExcept(uuid, removeTabPacket);
    }

    private void broadcastExcept(UUID excludedUuid, Packet<?> packet) {
        for (ServerPlayer player : playerList.getPlayers()) {
            if (player == null || player.getUUID().equals(excludedUuid)) continue;
            if (isRealPlayer(player)) {
                player.connection.send(packet);
            }
        }
    }

    private void broadcastInLevelExcept(ServerLevel targetLevel, UUID excludedUuid, Packet<?> packet) {
        for (ServerPlayer player : playerList.getPlayers()) {
            if (player == null || player.getUUID().equals(excludedUuid)) continue;
            if (player.getLevel() != targetLevel) continue;
            if (isRealPlayer(player)) {
                player.connection.send(packet);
            }
        }
    }

    private boolean isRealPlayer(ServerPlayer player) {
        return player.connection != null
                && !(player.connection instanceof FakeServerGamePacketListenerImpl)
                && !(player.connection.connection instanceof FakeNetworkManager);
    }
}
