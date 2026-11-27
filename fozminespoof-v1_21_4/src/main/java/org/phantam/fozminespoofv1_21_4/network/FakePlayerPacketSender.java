package org.phantam.fozminespoofv1_21_4.network;

import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;

/**
 * Broadcasts packets to all real players to show, update, or hide a fake player in 1.21.4.
 * Excludes simulated fake player connections to prevent recursive packet loops.
 */
public class FakePlayerPacketSender {

    private final PlayerList playerList;

    public FakePlayerPacketSender(PlayerList playerList) {
        this.playerList = playerList;
    }

    public void sendSpawnPackets(ServerPlayer fakePlayer, String name, boolean hideTab) {
        ClientboundPlayerInfoUpdatePacket tabPacket =
                ClientboundPlayerInfoUpdatePacket.createSinglePlayerInitializing(fakePlayer, !hideTab);
        broadcastExcept(fakePlayer.getUUID(), tabPacket);

        ClientboundAddEntityPacket spawnPacket = new ClientboundAddEntityPacket(
                fakePlayer.getId(),
                fakePlayer.getUUID(),
                fakePlayer.getX(),
                fakePlayer.getY(),
                fakePlayer.getZ(),
                fakePlayer.getXRot(),
                fakePlayer.getYRot(),
                fakePlayer.getType(),
                0,
                Vec3.ZERO,
                fakePlayer.getYHeadRot()
        );
        ClientboundRotateHeadPacket headPacket = new ClientboundRotateHeadPacket(
                fakePlayer,
                (byte) (fakePlayer.getYRot() * 256.0F / 360.0F)
        );

        ServerLevel targetLevel = fakePlayer.serverLevel();
        broadcastInLevelExcept(targetLevel, fakePlayer.getUUID(), spawnPacket);
        broadcastInLevelExcept(targetLevel, fakePlayer.getUUID(), headPacket);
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
            if (player.serverLevel() != targetLevel) continue;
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
