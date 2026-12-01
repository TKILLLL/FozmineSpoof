package org.phantam.fozminespoofcore.ai.executor.reflex;

import org.bukkit.Location;
import org.bukkit.World;
import org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter;
import org.phantam.fozminespoofcore.ai.model.ReflexState;

/**
 * Triggers {@link ReflexState#AVOID_HAZARD} for lava/fire/cactus/magma hazards or steep drops ahead.
 */
public class HazardAvoidanceReflexRule implements ReflexRule {

    @Override
    public int priority() {
        return 40;
    }

    @Override
    public ReflexState evaluate(ReflexContext context) {
        if (context == null) {
            return ReflexState.NONE;
        }
        ReflexContext.ReflexTracker tracker = context.getTracker();
        if (tracker != null && tracker.hazardCooldownTicks > 0) {
            return ReflexState.NONE;
        }
        if (hasHazardAhead(context.getWorldAdapter(), context.getLocation(),
                context.isInBotWorld(), context.isStayInsideLoadedChunks(), context.isAirborne())) {
            if (tracker != null) {
                tracker.resetWindow();
                tracker.hazardCooldownTicks = ReflexContext.HAZARD_COOLDOWN_TICKS;
            }
            return ReflexState.AVOID_HAZARD;
        }
        return ReflexState.NONE;
    }

    public static boolean hasHazardAhead(BotWorldAdapter worldAdapter,
                                         Location loc,
                                         boolean inBotWorld,
                                         boolean stayInsideLoadedChunks) {
        return hasHazardAhead(worldAdapter, loc, inBotWorld, stayInsideLoadedChunks, false);
    }

    public static boolean hasHazardAhead(BotWorldAdapter worldAdapter,
                                         Location loc,
                                         boolean inBotWorld,
                                         boolean stayInsideLoadedChunks,
                                         boolean airborne) {
        if (worldAdapter == null || loc == null || loc.getWorld() == null) {
            return false;
        }
        World world = loc.getWorld();
        int curX = loc.getBlockX();
        int curY = loc.getBlockY();
        int curZ = loc.getBlockZ();

        int[] ahead = ReflexContext.stepAheadOffset(loc.getYaw(), 1.0);
        int ax = curX + ahead[0];
        int az = curZ + ahead[1];

        boolean curLoaded = ReflexContext.isBlockChunkLoaded(worldAdapter, world, curX, curZ, stayInsideLoadedChunks);
        boolean aheadLoaded = ReflexContext.isBlockChunkLoaded(worldAdapter, world, ax, az, stayInsideLoadedChunks);

        if (aheadLoaded && (worldAdapter.isHazardBlock(world, ax, curY, az)
                || worldAdapter.isHazardBlock(world, ax, curY - 1, az)
                || worldAdapter.isHazardBlock(world, ax, curY + 1, az))) {
            return true;
        }
        if (curLoaded && (worldAdapter.isHazardBlock(world, curX, curY, curZ)
                || worldAdapter.isHazardBlock(world, curX, curY - 1, curZ))) {
            return true;
        }

        if (inBotWorld || !aheadLoaded || airborne) {
            return false;
        }

        if (worldAdapter.isPassableBlock(world, ax, curY, az) && !worldAdapter.isWater(world, ax, curY, az)) {
            for (int depth = 1; depth <= ReflexContext.STEEP_DROP_SCAN_DEPTH; depth++) {
                int checkY = curY - depth;
                if (worldAdapter.isSolidBlock(world, ax, checkY, az)
                        || worldAdapter.isWater(world, ax, checkY, az)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }
}
