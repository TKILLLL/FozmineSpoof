package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#LOOK_AROUND} action: smoothly rotates head toward a target location.
 */
public class LookAroundAction implements BotAction {

    @Override
    public StrategicState state() {
        return StrategicState.LOOK_AROUND;
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        Player bot = context.getBot();
        Location currentLoc = context.getCurrentLocation();
        if (currentLoc == null) {
            return false;
        }
        context.getWorldAdapter().setSprinting(bot, false);

        Location targetLoc = context.getTargetLocation();
        Location lookTarget = targetLoc != null
                ? targetLoc
                : context.getPhysicsEngine().pickRandomLookLocation(currentLoc);

        Location rotated = context.getPhysicsEngine().smoothLookAt(bot, currentLoc, lookTarget);
        if (rotated != null && lookTarget != null) {
            double yawErr = Math.abs(BotMotionHumanizer.shortestAngleDelta(
                    rotated.getYaw(), computeTargetYaw(currentLoc, lookTarget)));
            if (context.getMaxDurationTicks() == 0 && yawErr < 2.5) {
                synchronized (context.getState()) {
                    context.getState().actionCompleted = true;
                }
            }
        }
        return true;
    }

    private static double computeTargetYaw(Location from, Location to) {
        double dx = to.getX() - from.getX();
        double dz = to.getZ() - from.getZ();
        return BotMotionHumanizer.normalizeYaw(Math.toDegrees(Math.atan2(-dx, dz)));
    }
}
