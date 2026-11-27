package org.phantam.fozminespoofv1_21_4.factory;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;

/**
 * Custom ServerPlayer implementation for fake (NPC) players in Minecraft 1.21.4.
 * Overrides critical methods to eliminate heavy tick logic, making bots
 * completely passive and CPU-efficient while remaining visible to clients.
 */
public class FakeServerPlayer extends ServerPlayer {

    public FakeServerPlayer(MinecraftServer server, ServerLevel level, GameProfile profile, ClientInformation clientInfo) {
        super(server, level, profile, clientInfo);
        this.setInvulnerable(true);
    }

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        return false;
    }

    @Override
    public void tick() {
        this.baseTick();
    }

    @Override
    public void doTick() {
        // No-op: prevents tick-dependent player logic.
    }

    @Override
    public boolean isSpectator() {
        return false;
    }

    @Override
    public BlockPos adjustSpawnLocation(ServerLevel level, BlockPos pos) {
        // Return pos directly without probing/loading overworld spawn chunks during placeNewPlayer.
        return pos;
    }

    @Override
    public boolean isCreative() {
        return true;
    }
}
