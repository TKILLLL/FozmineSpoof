package org.phantam.fozminespoofcore.ai.plan;

import java.util.Objects;

/**
 * Concrete controller decision returned by {@link BotPlanController#handleException}.
 */
public record TaskExceptionDecision(
        TaskExceptionTrigger trigger,
        TaskExceptionAction action,
        GoalType fallbackGoal,
        int recoveryDurationTicks,
        boolean suspendActiveTask,
        String note
) {
    public TaskExceptionDecision {
        Objects.requireNonNull(trigger, "trigger");
        action = (action != null) ? action : TaskExceptionAction.CONTINUE_CURRENT_STEP;
        fallbackGoal = (fallbackGoal != null) ? fallbackGoal : GoalType.NONE;
        recoveryDurationTicks = Math.max(0, recoveryDurationTicks);
        note = (note != null) ? note.trim() : "";
    }
}
