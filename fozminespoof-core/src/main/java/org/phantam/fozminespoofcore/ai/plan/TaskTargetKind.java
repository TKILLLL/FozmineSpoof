package org.phantam.fozminespoofcore.ai.plan;

/**
 * Semantic target category pursued by a {@link TaskStepSpec}.
 */
public enum TaskTargetKind {
    NONE,
    HOSTILE_PLAYER,
    NAMED_OR_NEAREST_PLAYER,
    SHEEP,
    PASSIVE_ANIMAL,
    HOSTILE_MOB,
    WOOD_LOG,
    STONE_OR_ORE,
    EDIBLE_SOURCE,
    BLUEPRINT_VOXEL,
    WAYPOINT
}
