package org.phantam.fozminespoofcore.ai.executor.action;

import org.phantam.fozminespoofcore.ai.model.StrategicState;

/**
 * Strategy interface for tick-level strategic bot actions.
 */
public interface BotAction {

    StrategicState state();

    default void onStart(BotExecutionContext context) {
    }

    /**
     * Advances the action by one server tick.
     *
     * @return {@code true} to keep running, or {@code false} when completed or cancelled.
     */
    boolean onTick(BotExecutionContext context);

    default void onStop(BotExecutionContext context) {
    }
}
