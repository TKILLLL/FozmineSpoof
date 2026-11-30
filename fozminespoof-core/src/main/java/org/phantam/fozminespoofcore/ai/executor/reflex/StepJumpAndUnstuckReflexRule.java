package org.phantam.fozminespoofcore.ai.executor.reflex;

import org.bukkit.Location;
import org.bukkit.World;
import org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter;
import org.phantam.fozminespoofcore.ai.model.ReflexState;

/**
 * Triggers {@link ReflexState#UNSTUCK} when horizontal displacement stalls over a 25-tick moving window,
 * or {@link ReflexState#STEP_JUMP} when a 1-block solid obstacle with 2-block headroom lies ahead.
 */
public class StepJumpAndUnstuckReflexRule implements ReflexRule {

    @Override
    public int priority() {
        return 50;
    }

    @Override
    public ReflexState evaluate(ReflexContext context) {
        if (context == null || context.getLocation() == null) {
            return ReflexState.NONE;
        }
        if (recordAndCheckUnstuck(context.getTracker(), context.getLocation(), context.isTryingToMove())) {
            return ReflexState.UNSTUCK;
        }
        if (hasStepJumpObstacleAhead(context.getWorldAdapter(), context.getLocation(), context.isStayInsideLoadedChunks())) {
            return ReflexState.STEP_JUMP;
        }
        return ReflexState.NONE;
    }

    public static boolean recordAndCheckUnstuck(ReflexContext.ReflexTracker tracker,
                                                Location loc,
                                                boolean tryingToMove) {
        if (tracker == null || loc == null) {
            return false;
        }
        if (!tryingToMove) {
            tracker.resetWindow();
            return false;
        }
        tracker.positions.addLast(new double[]{loc.getX(), loc.getY(), loc.getZ()});
        while (tracker.positions.size() > ReflexContext.UNSTUCK_WINDOW_TICKS) {
            tracker.positions.pollFirst();
        }
        if (tracker.positions.size() < ReflexContext.UNSTUCK_WINDOW_TICKS) {
            return false;
        }
        double[] oldest = tracker.positions.peekFirst();
        if (oldest == null) {
            return false;
        }
        double displacement = Math.hypot(loc.getX() - oldest[0], loc.getZ() - oldest[2]);
        if (displacement < ReflexContext.UNSTUCK_MIN_DISPLACEMENT) {
            tracker.resetWindow();
            return true;
        }
        return false;
    }

    public static boolean hasStepJumpObstacleAhead(BotWorldAdapter worldAdapter,
                                                   Location loc,
                                                   boolean stayInsideLoadedChunks) {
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
        if (ax == curX && az == curZ) {
            return false;
        }
        if (!ReflexContext.isBlockChunkLoaded(worldAdapter, world, curX, curZ, stayInsideLoadedChunks)
                || !ReflexContext.isBlockChunkLoaded(worldAdapter, world, ax, az, stayInsideLoadedChunks)) {
            return false;
        }

        return worldAdapter.isSolidBlock(world, ax, curY, az)
                && worldAdapter.isPassableBlock(world, ax, curY + 1, az)
                && worldAdapter.isPassableBlock(world, ax, curY + 2, az)
                && worldAdapter.isPassableBlock(world, curX, curY + 2, curZ);
    }
}
