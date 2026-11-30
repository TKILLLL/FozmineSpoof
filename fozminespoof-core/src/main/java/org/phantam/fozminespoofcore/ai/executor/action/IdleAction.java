package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#IDLE} action: clears sprinting, applies subtle idle head motion,
 * and maintains void-world altitude safety when applicable.
 */
public class IdleAction implements BotAction {

    @Override
    public StrategicState state() {
        return StrategicState.IDLE;
    }

    @Override
    public void onStart(BotExecutionContext context) {
        context.getWorldAdapter().setSprinting(context.getBot(), false);
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        Player bot = context.getBot();
        Location currentLoc = context.getCurrentLocation();
        MotionClip.TickFrame frame = context.getTickFrame();

        context.getWorldAdapter().setSprinting(bot, false);
        if (currentLoc != null && frame != null
                && (Math.abs(frame.deltaYaw()) > 0.01f || Math.abs(frame.deltaPitch()) > 0.01f)) {
            float yaw = BotMotionHumanizer.normalizeYaw(currentLoc.getYaw() + frame.deltaYaw());
            float pitch = BotMotionHumanizer.clampPitch(currentLoc.getPitch() + frame.deltaPitch());
            context.getWorldAdapter().setRotation(bot, yaw, pitch);
        }
        if (context.getPhysicsEngine().isInBotWorld(bot)
                && context.getPhysicsEngine().isAvoidBotworldGravity()) {
            context.getPhysicsEngine().holdVoidWorldAltitude(bot);
        }
        return true;
    }
}
