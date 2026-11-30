package org.phantam.fozminespoofcore.ai.executor.reflex;

import org.phantam.fozminespoofcore.ai.model.ReflexState;

/**
 * Priority-ordered reflex rule evaluated each tick before strategic action execution.
 */
public interface ReflexRule {

    /**
     * Lower values indicate higher evaluation priority.
     */
    int priority();

    /**
     * Evaluates this rule for the current bot tick context.
     *
     * @return a non-null {@link ReflexState} ({@link ReflexState#NONE} when not triggered).
     */
    ReflexState evaluate(ReflexContext context);
}
