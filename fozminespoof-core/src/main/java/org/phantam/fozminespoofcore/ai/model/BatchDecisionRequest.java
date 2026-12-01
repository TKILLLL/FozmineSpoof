package org.phantam.fozminespoofcore.ai.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.util.List;

/**
 * Outbound batch decision request DTO sent to the LLM coordinator.
 */
public record BatchDecisionRequest(
        ServerBehaviorProfile serverProfile,
        long serverTick,
        String worldTimePhase,
        List<BotSnapshot> bots
) {
    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .create();

    public BatchDecisionRequest {
        serverProfile = (serverProfile != null) ? serverProfile.validated() : ServerBehaviorProfile.coldStartDefault();
        worldTimePhase = (worldTimePhase != null && !worldTimePhase.isBlank()) ? worldTimePhase.trim() : "DAY";
        bots = (bots != null) ? List.copyOf(bots) : List.of();
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    public static BatchDecisionRequest fromJson(String json) {
        if (json == null || json.isBlank()) {
            return new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 0L, "DAY", List.of());
        }
        BatchDecisionRequest parsed = GSON.fromJson(json, BatchDecisionRequest.class);
        return parsed != null
                ? new BatchDecisionRequest(parsed.serverProfile, parsed.serverTick, parsed.worldTimePhase, parsed.bots)
                : new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 0L, "DAY", List.of());
    }

    /**
     * Per-bot state snapshot included in a {@link BatchDecisionRequest}.
     */
    public record BotSnapshot(
            String botId,
            String botName,
            String personality,
            String speakingStyle,
            String equipmentSummary,
            StrategicState currentState,
            ReflexState activeReflex,
            String triggerReason,
            ContextVector context,
            String world,
            double x,
            double y,
            double z,
            String biome,
            String nearestEntityName,
            String recentChatSnippet,
            String recentActionLog,
            String activeGoalSummary
    ) {
        public BotSnapshot {
            botId = (botId != null) ? botId.trim() : "";
            botName = (botName != null) ? botName.trim() : "";
            personality = (personality != null) ? personality.trim() : "";
            speakingStyle = (speakingStyle != null) ? speakingStyle.trim() : "";
            equipmentSummary = (equipmentSummary != null) ? equipmentSummary.trim() : "";
            currentState = (currentState != null) ? currentState : StrategicState.IDLE;
            activeReflex = (activeReflex != null) ? activeReflex : ReflexState.NONE;
            triggerReason = (triggerReason != null) ? triggerReason.trim() : "";
            world = (world != null) ? world.trim() : "";
            x = Double.isFinite(x) ? x : 0.0;
            y = Double.isFinite(y) ? y : 0.0;
            z = Double.isFinite(z) ? z : 0.0;
            biome = (biome != null) ? biome.trim() : "";
            nearestEntityName = (nearestEntityName != null) ? nearestEntityName.trim() : "";
            recentChatSnippet = (recentChatSnippet != null) ? recentChatSnippet.trim() : "";
            recentActionLog = (recentActionLog != null) ? recentActionLog.trim() : "";
            activeGoalSummary = (activeGoalSummary != null) ? activeGoalSummary.trim() : "";
        }

        public BotSnapshot(
                String botId,
                String botName,
                String personality,
                String speakingStyle,
                String equipmentSummary,
                StrategicState currentState,
                ReflexState activeReflex,
                String triggerReason,
                ContextVector context,
                String world,
                double x,
                double y,
                double z,
                String biome,
                String nearestEntityName,
                String recentChatSnippet
        ) {
            this(botId,
                    botName,
                    personality,
                    speakingStyle,
                    equipmentSummary,
                    currentState,
                    activeReflex,
                    triggerReason,
                    context,
                    world,
                    x,
                    y,
                    z,
                    biome,
                    nearestEntityName,
                    recentChatSnippet,
                    "",
                    "");
        }

        public BotSnapshot(
                String botId,
                StrategicState currentState,
                ReflexState activeReflex,
                String triggerReason,
                ContextVector context,
                String world,
                double x,
                double y,
                double z,
                String biome,
                String nearestEntityName,
                String recentChatSnippet
        ) {
            this(botId,
                    "",
                    "",
                    "",
                    "",
                    currentState,
                    activeReflex,
                    triggerReason,
                    context,
                    world,
                    x,
                    y,
                    z,
                    biome,
                    nearestEntityName,
                    recentChatSnippet,
                    "",
                    "");
        }

        public BotSnapshot(
                String botId,
                String currentState,
                String activeReflex,
                String triggerReason,
                ContextVector context,
                String world,
                double x,
                double y,
                double z,
                String biome,
                String nearestEntityName,
                String recentChatSnippet
        ) {
            this(botId,
                    "",
                    "",
                    "",
                    "",
                    StrategicState.fromString(currentState),
                    ReflexState.fromString(activeReflex),
                    triggerReason,
                    context,
                    world,
                    x,
                    y,
                    z,
                    biome,
                    nearestEntityName,
                    recentChatSnippet,
                    "",
                    "");
        }
    }
}
