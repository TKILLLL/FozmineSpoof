package org.phantam.fozminespoofcore.ai.plan;

/**
 * Immutable snapshot of a bot's survival safety state used for exception evaluation and resume gating.
 */
public record TaskSafetySnapshot(
        double healthRatio,
        double retreatThreshold,
        int foodLevel,
        boolean hasSafeFood,
        boolean immediateThreatNearby,
        long currentTick
) {
    public TaskSafetySnapshot {
        healthRatio = Double.isFinite(healthRatio) ? Math.max(0.0, Math.min(1.0, healthRatio)) : 1.0;
        retreatThreshold = Double.isFinite(retreatThreshold) ? Math.max(0.0, Math.min(1.0, retreatThreshold)) : 0.30;
        foodLevel = Math.max(0, Math.min(20, foodLevel));
        currentTick = Math.max(0L, currentTick);
    }

    /**
     * Returns a nominal healthy/safe snapshot at {@code currentTick}.
     */
    public static TaskSafetySnapshot safe(long currentTick) {
        return new TaskSafetySnapshot(1.0, 0.30, 20, true, false, currentTick);
    }

    /**
     * Returns {@code true} when it is safe to resume a suspended task after {@code suspendedDurationTicks}
     * (either health exceeds retreat threshold with no immediate threat, or the 200-tick escape hatch
     * has elapsed with no immediate threat).
     */
    public boolean isSafeToResume(long suspendedDurationTicks) {
        if (immediateThreatNearby) {
            return false;
        }
        if (healthRatio > retreatThreshold) {
            return true;
        }
        return suspendedDurationTicks >= 200L;
    }
}
