package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.executor.world.BotPhysicsEngine;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.util.Objects;

/**
 * Strategic {@link StrategicState#FLEE} action: sprints away from {@code threatLocation}
 * until reaching {@link BotPhysicsEngine#FLEE_SAFE_DISTANCE} and holding for at least
 * {@link #MIN_FLEE_HOLD_TICKS} ticks to prevent {@code IDLE <-> FLEE} thrashing.
 */
public class FleeAction implements BotAction {

    public static final int MIN_FLEE_HOLD_TICKS = 20;

    @Override
    public StrategicState state() {
        return StrategicState.FLEE;
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        Player bot = context.getBot();
        Location currentLoc = context.getCurrentLocation();
        if (currentLoc == null) {
            return false;
        }
        Location threatLoc = context.getThreatLocation();
        Location fleeTarget = context.getTargetLocation();

        if (fleeTarget == null && threatLoc == null) {
            context.setReflexState(ReflexState.NONE);
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }

        boolean sameWorldThreat = threatLoc != null
                && Objects.equals(currentLoc.getWorld(), threatLoc.getWorld());
        boolean threatStillClose = sameWorldThreat
                && currentLoc.distanceSquared(threatLoc) < BotPhysicsEngine.FLEE_SAFE_DISTANCE * BotPhysicsEngine.FLEE_SAFE_DISTANCE;
        boolean minHoldActive = context.getElapsedTicks() < MIN_FLEE_HOLD_TICKS;

        if (!threatStillClose && !minHoldActive) {
            context.setReflexState(ReflexState.NONE);
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }

        if (fleeTarget == null
                || !BotExecutionContext.isSameWorld(currentLoc, fleeTarget)
                || BotExecutionContext.horizontalDistSq(currentLoc, fleeTarget) <= MoveToAction.ARRIVAL_RADIUS * MoveToAction.ARRIVAL_RADIUS) {
            fleeTarget = (sameWorldThreat)
                    ? context.getPhysicsEngine().computeFleeDestination(currentLoc, threatLoc)
                    : computeForwardFleeDestination(currentLoc);
            context.setTargetLocation(fleeTarget);
        }

        if (fleeTarget != null) {
            context.getPhysicsEngine().stepHorizontallyToward(
                    bot, currentLoc, fleeTarget, context.getTickFrame(), context.getReflexState(), true);
        }
        return true;
    }

    @Override
    public void onStop(BotExecutionContext context) {
        context.setReflexState(ReflexState.NONE);
        context.getWorldAdapter().setSprinting(context.getBot(), false);
    }

    private static Location computeForwardFleeDestination(Location botLoc) {
        double yawRad = Math.toRadians(botLoc.getYaw());
        double dx = -Math.sin(yawRad);
        double dz = Math.cos(yawRad);
        return new Location(
                botLoc.getWorld(),
                botLoc.getX() + dx * BotPhysicsEngine.FLEE_SAFE_DISTANCE,
                botLoc.getY(),
                botLoc.getZ() + dz * BotPhysicsEngine.FLEE_SAFE_DISTANCE
        );
    }
}
