package org.phantam.fozminespoofcore.ai.model;

import java.util.List;
import java.util.Map;

/**
 * Aggregated snapshot of collected human behavior metrics for periodic profile learning.
 */
public record BehaviorSummarySnapshot(
        int totalClips,
        int newSamplesSinceLastLearn,
        double observedSprintJumpRate,
        double observedCombatStrafeIntensity,
        double observedIdleLookFrequency,
        double avgEatFoodLevel,
        int eatObservationCount,
        double avgRetreatHealthRatio,
        int retreatObservationCount,
        Map<String, Integer> actionTagCounts,
        Map<String, Integer> commandCounts,
        List<String> recentChatSamples
) {
    public BehaviorSummarySnapshot {
        totalClips = Math.max(0, totalClips);
        newSamplesSinceLastLearn = Math.max(0, newSamplesSinceLastLearn);
        observedSprintJumpRate = sanitizeFinite(observedSprintJumpRate);
        observedCombatStrafeIntensity = sanitizeFinite(observedCombatStrafeIntensity);
        observedIdleLookFrequency = sanitizeFinite(observedIdleLookFrequency);
        avgEatFoodLevel = sanitizeFinite(avgEatFoodLevel);
        eatObservationCount = Math.max(0, eatObservationCount);
        avgRetreatHealthRatio = sanitizeFinite(avgRetreatHealthRatio);
        retreatObservationCount = Math.max(0, retreatObservationCount);
        actionTagCounts = (actionTagCounts != null) ? Map.copyOf(actionTagCounts) : Map.of();
        commandCounts = (commandCounts != null) ? Map.copyOf(commandCounts) : Map.of();
        recentChatSamples = (recentChatSamples != null) ? List.copyOf(recentChatSamples) : List.of();
    }

    private static double sanitizeFinite(double value) {
        return Double.isFinite(value) ? value : 0.0;
    }
}
