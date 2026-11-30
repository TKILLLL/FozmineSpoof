package org.phantam.fozminespoofcore.ai.executor.reflex;

import org.bukkit.Location;
import org.bukkit.World;
import org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter;
import org.phantam.fozminespoofcore.ai.model.ReflexState;

/**
 * Triggers {@link ReflexState#SWIMMING} when immersed in water at feet or body height.
 */
public class SwimmingReflexRule implements ReflexRule {

    @Override
    public int priority() {
        return 30;
    }

    @Override
    public ReflexState evaluate(ReflexContext context) {
        if (context == null) {
            return ReflexState.NONE;
        }
        if (isWaterImmersed(context.getWorldAdapter(), context.getLocation(), context.isStayInsideLoadedChunks())) {
            context.getTracker().resetWindow();
            return ReflexState.SWIMMING;
        }
        return ReflexState.NONE;
    }

    public static boolean isWaterImmersed(BotWorldAdapter worldAdapter,
                                          Location loc,
                                          boolean stayInsideLoadedChunks) {
        if (worldAdapter == null || loc == null || loc.getWorld() == null) {
            return false;
        }
        World world = loc.getWorld();
        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();
        if (!ReflexContext.isBlockChunkLoaded(worldAdapter, world, bx, bz, stayInsideLoadedChunks)) {
            return false;
        }
        return worldAdapter.isWater(world, bx, by, bz) || worldAdapter.isWater(world, bx, by + 1, bz);
    }
}
