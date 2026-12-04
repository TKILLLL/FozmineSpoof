package org.phantam.fozminespoofcore.ai.plan;

/**
 * Runtime exception or interruption triggers evaluated against a {@link TaskTemplate}'s rules.
 */
public enum TaskExceptionTrigger {
    LOW_HEALTH,
    HUNGRY_WITH_FOOD,
    NO_SAFE_FOOD,
    ATTACKED_BY_INVULNERABLE,
    AMBUSHED_BY_PLAYER,
    AMBUSHED_BY_MOB,
    TARGET_LOST_OR_INVALID,
    NO_RESOURCE_FOUND,
    CONFIG_PERMISSION_BLOCKED,
    STEP_STALLED,
    COLLABORATOR_ASSISTED
}
