package org.phantam.fozminespoofcore.ai.model;

import org.bukkit.entity.Player;

import java.util.UUID;

/**
 * Decoupling interface between the strategic dispatcher and the tick-level behavior executor.
 */
public interface DecisionApplier {

    void applyStrategicDecision(Player bot, BatchDecisionResponse.BotCommand command);

    StrategicState getCurrentStrategicState(UUID botId);

    ReflexState getCurrentReflexState(UUID botId);

    boolean isActionCompleted(UUID botId);
}
