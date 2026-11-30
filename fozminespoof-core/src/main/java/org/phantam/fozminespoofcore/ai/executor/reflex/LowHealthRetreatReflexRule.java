package org.phantam.fozminespoofcore.ai.executor.reflex;

import org.bukkit.entity.Entity;
import org.phantam.fozminespoofcore.ai.model.ReflexState;

/**
 * Highest-priority reflex rule: retreats immediately when health drops at or below
 * the server profile's {@code retreat_health_threshold} while threatened.
 */
public class LowHealthRetreatReflexRule implements ReflexRule {

    @Override
    public int priority() {
        return 10;
    }

    @Override
    public ReflexState evaluate(ReflexContext context) {
        if (context == null || context.getHealthRatio() > context.getRetreatThreshold()) {
            return ReflexState.NONE;
        }
        Entity threat = context.getNearestThreat();
        if (threat != null) {
            return context.triggerThreatReflex(threat, "low_health_retreat");
        }
        if (context.consumeHeldThreatIfActive()) {
            return ReflexState.LOW_HEALTH_RETREAT;
        }
        return ReflexState.NONE;
    }
}
