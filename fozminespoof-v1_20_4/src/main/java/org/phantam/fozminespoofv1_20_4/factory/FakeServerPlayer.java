package org.phantam.fozminespoofv1_20_4.factory;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;

/**
 * Custom ServerPlayer implementation for fake (NPC) players in Minecraft 1.20.4.
 * Overrides critical methods to eliminate heavy tick logic, making bots
 * completely passive and CPU-efficient while remaining visible to clients.
 */
public class FakeServerPlayer extends ServerPlayer {

    public FakeServerPlayer(MinecraftServer server, ServerLevel level, GameProfile profile, ClientInformation clientInfo) {
        super(server, level, profile, clientInfo);
        this.setInvulnerable(true);
    }

    @Override
    public void tick() {
        this.baseTick();
    }

    @Override
    public void doTick() {
        // No-op: prevents any tick-dependent player logic.
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        return false;
    }

    @Override
    public boolean isSpectator() {
        return false;
    }

    @Override
    public void fudgeSpawnLocation(ServerLevel level) {
        // No-op: avoid probing/loading overworld spawn chunks during placeNewPlayer.
    }

    @Override
    public boolean isCreative() {
        return true;
    }
}
