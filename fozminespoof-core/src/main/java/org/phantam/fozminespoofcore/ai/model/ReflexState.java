package org.phantam.fozminespoofcore.ai.model;

import java.util.Locale;

/**
 * Tick-level reflex overrides that preempt or modulate strategic behavior.
 */
public enum ReflexState {
    NONE,
    AMBUSHED,
    STEP_JUMP,
    SWIMMING,
    UNSTUCK,
    AVOID_HAZARD,
    LOW_HEALTH_RETREAT;

    /**
     * Parses a reflex state name case-insensitively, defaulting to {@link #NONE} when blank or unrecognized.
     */
    public static ReflexState fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        String normalized = raw.trim()
                .toUpperCase(Locale.ROOT)
                .replace('-', '_')
                .replace(' ', '_');
        try {
            return ReflexState.valueOf(normalized);
        } catch (IllegalArgumentException ignored) {
            return NONE;
        }
    }
}
