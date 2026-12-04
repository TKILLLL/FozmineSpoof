package org.phantam.fozminespoofcore.ai.plan;

import java.util.Locale;

/**
 * High-level multi-phase goal types that a bot can plan and pursue across multiple action steps.
 */
public enum GoalType {
    NONE,
    HUNT_PLAYER,
    GATHER_WOOL,
    HARVEST_ANIMALS,
    GATHER_RESOURCES,
    MINE_ORES,
    HUNT_MOBS,
    FORAGE_FOOD,
    PATROL_AREA,
    EXPLORE,
    SOCIAL_FOLLOW,
    BUILD_SHELTER,
    BUILD_HOUSE;

    /**
     * Parses a goal type name or alias case-insensitively, defaulting to {@link #NONE} when blank or unrecognized.
     */
    public static GoalType fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        String normalized = raw.trim()
                .toUpperCase(Locale.ROOT)
                .replace('-', '_')
                .replace(' ', '_');
        return switch (normalized) {
            case "KILL_PLAYER", "PVP", "DUEL_PLAYER" -> HUNT_PLAYER;
            case "COLLECT_WOOL", "SHEAR_SHEEP", "WOOL" -> GATHER_WOOL;
            case "HUNT_ANIMALS", "GATHER_MEAT", "FARM_ANIMALS" -> HARVEST_ANIMALS;
            case "CHOP_WOOD", "GATHER_WOOD" -> GATHER_RESOURCES;
            case "MINE_RESOURCE", "MINE_STONE", "MINING" -> MINE_ORES;
            case "SLAY_MOBS", "SLAY_HOSTILES" -> HUNT_MOBS;
            case "FIND_FOOD", "RECOVER_HUNGER" -> FORAGE_FOOD;
            case "GUARD_AREA", "PATROL" -> PATROL_AREA;
            case "SCOUT", "ROAM" -> EXPLORE;
            case "SOCIALIZE_PLAYER", "COMPANION", "FOLLOW_PLAYER" -> SOCIAL_FOLLOW;
            default -> {
                try {
                    yield GoalType.valueOf(normalized);
                } catch (IllegalArgumentException ignored) {
                    yield NONE;
                }
            }
        };
    }

    /**
     * Returns {@code true} when this goal requires placing blocks from a {@link StructureBlueprint}.
     */
    public boolean isBuildGoal() {
        return this == BUILD_SHELTER || this == BUILD_HOUSE;
    }
}
