package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.executor.world.BotPhysicsEngine;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#FLEE} action: sprints away from {@code threatLocation}
 * until reaching {@link BotPhysicsEngine#FLEE_SAFE_DISTANCE}.
 */
public class FleeAction implements BotAction {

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

        if (threatLoc != null
                && currentLoc.distanceSquared(threatLoc) >= BotPhysicsEngine.FLEE_SAFE_DISTANCE * BotPhysicsEngine.FLEE_SAFE_DISTANCE) {
            context.setReflexState(ReflexState.NONE);
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }
        if (fleeTarget == null) {
            context.setReflexState(ReflexState.NONE);
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }

        if (BotExecutionContext.horizontalDistSq(currentLoc, fleeTarget) <= MoveToAction.ARRIVAL_RADIUS * MoveToAction.ARRIVAL_RADIUS
                && threatLoc != null) {
            fleeTarget = context.getPhysicsEngine().computeFleeDestination(currentLoc, threatLoc);
            context.setTargetLocation(fleeTarget);
        }

        context.getPhysicsEngine().stepHorizontallyToward(
                bot, currentLoc, fleeTarget, context.getTickFrame(), context.getReflexState(), true);
        return true;
    }

    @Override
    public void onStop(BotExecutionContext context) {
        context.setReflexState(ReflexState.NONE);
        context.getWorldAdapter().setSprinting(context.getBot(), false);
    }
}
