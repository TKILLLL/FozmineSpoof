package org.phantam.fozminespoofcore.ai.executor.action;

import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategic {@link StrategicState#CHAT} action: executes sanitized chat or allowlisted command
 * while enforcing global/per-bot cooldowns and optional chat engine delegation.
 */
public class ChatAction implements BotAction {

    @Override
    public StrategicState state() {
        return StrategicState.CHAT;
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        context.getWorldAdapter().setSprinting(context.getBot(), false);
        String pending = context.getPendingChatMessage();
        if (pending != null && !pending.isBlank()) {
            context.executeChatOrCommand(pending);
        }
        context.clearPendingChatMessage();
        return false;
    }
}
