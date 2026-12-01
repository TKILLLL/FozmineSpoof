package org.phantam.fozminespoofcore.ai.plan;

import java.util.Locale;

/**
 * High-level multi-phase goal types that a bot can plan and pursue across multiple action steps.
 */
public enum GoalType {
    NONE,
    BUILD_SHELTER,
    BUILD_HOUSE,
    GATHER_RESOURCES,
    EXPLORE,
    HUNT_MOBS,
    PATROL_AREA;

    /**
     * Parses a goal type name case-insensitively, defaulting to {@link #NONE} when blank or unrecognized.
     */
    public static GoalType fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        String normalized = raw.trim()
                .toUpperCase(Locale.ROOT)
                .replace('-', '_')
                .replace(' ', '_');
        try {
            return GoalType.valueOf(normalized);
        } catch (IllegalArgumentException ignored) {
            return NONE;
        }
    }

    /**
     * Returns {@code true} when this goal requires placing blocks from a {@link StructureBlueprint}.
     */
    public boolean isBuildGoal() {
        return this == BUILD_SHELTER || this == BUILD_HOUSE;
    }
}
