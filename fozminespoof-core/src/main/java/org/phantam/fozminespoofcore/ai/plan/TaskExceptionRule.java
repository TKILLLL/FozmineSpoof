package org.phantam.fozminespoofcore.ai.plan;

import java.util.Objects;

/**
 * Declarative exception-handling rule attached to a {@link TaskTemplate}.
 */
public record TaskExceptionRule(
        TaskExceptionTrigger trigger,
        TaskExceptionAction action,
        GoalType fallbackGoal,
        int recoveryDurationTicks,
        String note
) {
    public TaskExceptionRule {
        Objects.requireNonNull(trigger, "trigger");
        action = (action != null) ? action : TaskExceptionAction.ABORT_TASK_CLEANLY;
        fallbackGoal = (fallbackGoal != null) ? fallbackGoal : GoalType.NONE;
        recoveryDurationTicks = Math.max(0, recoveryDurationTicks);
        note = (note != null) ? note.trim() : "";
    }
}
