package org.phantam.fozminespoofv1_21_10.factory;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.level.GameType;

/**
 * Custom ServerPlayer implementation for fake (NPC) players in Minecraft 1.21.10.
 * Overrides critical methods to eliminate heavy tick logic, making bots
 * completely passive and CPU-efficient while remaining visible to clients,
 * while supporting opt-in mortal/survival mode.
 */
public class FakeServerPlayer extends ServerPlayer {

    private volatile boolean mortalMode = false;

    public FakeServerPlayer(MinecraftServer server, ServerLevel level, GameProfile profile, ClientInformation clientInfo) {
        super(server, level, profile, clientInfo);
        this.setInvulnerable(true);
    }

    public void setMortalMode(boolean mortal) {
        this.mortalMode = mortal;
        this.setInvulnerable(!mortal);
        if (this.gameMode != null && this.connection != null) {
            try {
                this.gameMode.changeGameModeForPlayer(mortal ? GameType.SURVIVAL : GameType.CREATIVE);
            } catch (Exception ignored) {
            }
        }
    }

    public boolean isMortalMode() {
        return this.mortalMode;
    }

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        if (!this.mortalMode) {
            return false;
        }
        return super.hurtServer(level, source, amount);
    }

    @Override
    public void tick() {
        if (!this.mortalMode) {
            this.baseTick();
            return;
        }
        if (this.connection == null) {
            this.baseTick();
            return;
        }
        try {
            super.tick();
            this.doTick();
        } catch (Exception ignored) {
        }
    }

    @Override
    public void doTick() {
        if (!this.mortalMode || this.connection == null) {
            return;
        }
        try {
            super.doTick();
        } catch (Exception ignored) {
        }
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
        if (!this.mortalMode) {
            return true;
        }
        return this.gameMode != null && this.gameMode.getGameModeForPlayer() == GameType.CREATIVE;
    }
}
