package org.phantam.fozminespoofcore.ai.model;

import java.util.Locale;

/**
 * High-level strategic behavior states assigned to a fake player.
 */
public enum StrategicState {
    IDLE,
    WANDER,
    MOVE_TO,
    MINE,
    GATHER,
    ATTACK,
    FLEE,
    EAT,
    CHAT,
    LOOK_AROUND,
    FOLLOW,
    SOCIALIZE,
    BUILD;

    /**
     * Parses a strategic state name case-insensitively, defaulting to {@link #IDLE} when blank or unrecognized.
     */
    public static StrategicState fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return IDLE;
        }
        String normalized = raw.trim()
                .toUpperCase(Locale.ROOT)
                .replace('-', '_')
                .replace(' ', '_');
        try {
            return StrategicState.valueOf(normalized);
        } catch (IllegalArgumentException ignored) {
            return IDLE;
        }
    }
}
