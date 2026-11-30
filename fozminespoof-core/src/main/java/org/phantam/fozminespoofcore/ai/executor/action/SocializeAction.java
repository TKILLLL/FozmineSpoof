package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#SOCIALIZE} action: faces nearby peer/player and optionally emits
 * rate-limited chat commentary.
 */
public class SocializeAction implements BotAction {

    @Override
    public StrategicState state() {
        return StrategicState.SOCIALIZE;
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        Player bot = context.getBot();
        Location currentLoc = context.getCurrentLocation();
        String pending = context.getPendingChatMessage();
        if (pending != null && !pending.isBlank()) {
            context.executeChatOrCommand(pending);
            context.clearPendingChatMessage();
        }
        Entity targetEntity = context.getTargetEntity();
        Location socialLoc = (targetEntity != null && targetEntity.isValid())
                ? targetEntity.getLocation()
                : context.getTargetLocation();
        if (currentLoc != null && socialLoc != null) {
            context.getPhysicsEngine().smoothLookAt(bot, currentLoc, socialLoc);
        }
        context.getWorldAdapter().setSprinting(bot, false);
        return true;
    }
}
