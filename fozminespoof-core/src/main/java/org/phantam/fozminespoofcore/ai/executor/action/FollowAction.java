package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#FOLLOW} action: tracks and follows a target entity or coordinate
 * while maintaining {@link #FOLLOW_DISTANCE}.
 */
public class FollowAction implements BotAction {

    public static final double FOLLOW_DISTANCE = 2.6;

    @Override
    public StrategicState state() {
        return StrategicState.FOLLOW;
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        Player bot = context.getBot();
        Location currentLoc = context.getCurrentLocation();
        if (currentLoc == null) {
            return false;
        }
        Entity targetEntity = context.getTargetEntity();
        Location followLoc = (targetEntity != null && targetEntity.isValid())
                ? targetEntity.getLocation()
                : context.getTargetLocation();
        if (followLoc == null || !BotExecutionContext.isSameWorld(currentLoc, followLoc)) {
            context.getWorldAdapter().setSprinting(bot, false);
            return false;
        }

        double distSq = BotExecutionContext.horizontalDistSq(currentLoc, followLoc);
        if (distSq > FOLLOW_DISTANCE * FOLLOW_DISTANCE) {
            context.getPhysicsEngine().stepHorizontallyToward(
                    bot, currentLoc, followLoc, context.getTickFrame(), context.getReflexState(), distSq > 36.0);
        } else {
            context.getPhysicsEngine().smoothLookAt(bot, currentLoc, followLoc);
            context.getWorldAdapter().setSprinting(bot, false);
        }
        return true;
    }

    @Override
    public void onStop(BotExecutionContext context) {
        context.getWorldAdapter().setSprinting(context.getBot(), false);
    }
}
