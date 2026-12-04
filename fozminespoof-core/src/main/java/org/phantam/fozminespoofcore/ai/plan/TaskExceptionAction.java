package org.phantam.fozminespoofcore.ai.plan;

/**
 * Recovery or transition actions emitted when a {@link TaskExceptionTrigger} fires.
 */
public enum TaskExceptionAction {
    FLEE_AND_EAT_THEN_RESUME,
    COUNTER_ATTACK_THEN_RESUME,
    DISENGAGE_FLEE_THEN_RESUME,
    EAT_IN_PLACE_THEN_RESUME,
    SKIP_TO_NEXT_STEP,
    SWITCH_FALLBACK_GOAL,
    CONTINUE_CURRENT_STEP,
    ABORT_TASK_CLEANLY
}
