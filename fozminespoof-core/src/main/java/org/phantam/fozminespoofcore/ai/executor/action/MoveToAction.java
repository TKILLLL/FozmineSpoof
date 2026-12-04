package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#MOVE_TO} action: walks or sprints toward a target coordinate
 * until within {@link #ARRIVAL_RADIUS}.
 */
public class MoveToAction implements BotAction {

    public static final double ARRIVAL_RADIUS = 1.0;

    @Override
    public StrategicState state() {
        return StrategicState.MOVE_TO;
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        return stepTowardTarget(context, ARRIVAL_RADIUS);
    }

    @Override
    public void onStop(BotExecutionContext context) {
        context.getWorldAdapter().setSprinting(context.getBot(), false);
    }

    static boolean stepTowardTarget(BotExecutionContext context, double arrivalRadius) {
        Location targetLoc = context.getTargetLocation();
        Location currentLoc = context.getCurrentLocation();
        if (targetLoc == null || currentLoc == null || !BotExecutionContext.isSameWorld(currentLoc, targetLoc)) {
            context.getWorldAdapter().setSprinting(context.getBot(), false);
            return false;
        }
        if (BotExecutionContext.horizontalDistSq(currentLoc, targetLoc) <= arrivalRadius * arrivalRadius) {
            context.getWorldAdapter().setSprinting(context.getBot(), false);
            return false;
        }
        MotionClip.TickFrame frame = context.getTickFrame();
        boolean sprint = frame != null && frame.sprinting();
        context.getPhysicsEngine().stepHorizontallyToward(
                context.getBot(), currentLoc, targetLoc, frame, context.getReflexState(), sprint);
        return true;
    }
}
