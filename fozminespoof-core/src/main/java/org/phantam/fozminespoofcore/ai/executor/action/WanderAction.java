package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#WANDER} action: picks a loaded-chunk-safe wander destination
 * when none is assigned and steps toward it until arrival.
 */
public class WanderAction implements BotAction {

    @Override
    public StrategicState state() {
        return StrategicState.WANDER;
    }

    @Override
    public void onStart(BotExecutionContext context) {
        if (context.getTargetLocation() == null) {
            Location currentLoc = context.getCurrentLocation();
            Location dest = context.getPhysicsEngine().pickWanderDestination(currentLoc);
            context.setTargetLocation(dest);
        }
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        if (context.getTargetLocation() == null) {
            onStart(context);
        }
        return MoveToAction.stepTowardTarget(context, MoveToAction.ARRIVAL_RADIUS);
    }

    @Override
    public void onStop(BotExecutionContext context) {
        context.getWorldAdapter().setSprinting(context.getBot(), false);
    }
}
