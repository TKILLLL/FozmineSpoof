package org.phantam.fozminespoofcore.ai.executor.world;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.List;

/**
 * Version-independent world/entity adapter isolating Bukkit API side-effects
 * for cross-version safety and deterministic unit testing.
 */
public interface BotWorldAdapter {

    Location getLocation(Player bot);

    void teleportAndRotate(Player bot, Location destination);

    void setRotation(Player bot, float yaw, float pitch);

    void setVelocity(Player bot, Vector velocity);

    Vector getVelocity(Player bot);

    void setSprinting(Player bot, boolean sprinting);

    void setSneaking(Player bot, boolean sneaking);

    void swingMainHand(Player bot);

    default boolean isChunkLoaded(World world, int chunkX, int chunkZ) {
        return world != null && world.isChunkLoaded(chunkX, chunkZ);
    }

    boolean isSolidBlock(World world, int x, int y, int z);

    boolean isPassableBlock(World world, int x, int y, int z);

    boolean isWater(World world, int x, int y, int z);

    boolean isHazardBlock(World world, int x, int y, int z);

    boolean hasSolidGroundBelow(Location loc);

    boolean breakBlock(Player bot, Block block);

    void playBlockHitEffect(Player bot, Block block);

    List<Entity> getNearbyEntities(Player bot, double radiusX, double radiusY, double radiusZ);

    Entity findEntity(Player bot, String targetIdentifier, double radius);

    void attackEntity(Player bot, Entity target, boolean applyDamage);

    boolean tryConsumeHeldFood(Player bot);

    void playEatAnimationTick(Player bot);

    void sendChat(Player bot, String message);

    boolean performCommand(Player bot, String commandWithoutLeadingSlash);

    boolean isBotAliveAndOnline(Player bot);

    String getWorldName(Player bot);

    double getHealthRatio(Player bot);

    int getFoodLevel(Player bot);
}
