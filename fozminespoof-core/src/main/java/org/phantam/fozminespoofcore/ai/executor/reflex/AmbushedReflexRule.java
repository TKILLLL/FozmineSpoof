package org.phantam.fozminespoofcore.ai.executor.reflex;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.phantam.fozminespoofcore.ai.model.ReflexState;

import java.util.Objects;

/**
 * Detects close hostile {@link Monster} ambushes or active threat-hold decay.
 */
public class AmbushedReflexRule implements ReflexRule {

    @Override
    public int priority() {
        return 20;
    }

    @Override
    public ReflexState evaluate(ReflexContext context) {
        if (context == null || context.getLocation() == null) {
            return ReflexState.NONE;
        }
        Entity threat = context.getNearestThreat();
        if (threat instanceof Monster) {
            Location threatLoc = threat.getLocation();
            if (threatLoc != null && Objects.equals(context.getLocation().getWorld(), threatLoc.getWorld())) {
                double distSq = context.getLocation().distanceSquared(threatLoc);
                if (distSq <= ReflexContext.AMBUSH_HOSTILE_RADIUS * ReflexContext.AMBUSH_HOSTILE_RADIUS) {
                    return context.triggerThreatReflex(threat, "hostile_ambush");
                }
            }
        }
        if (context.consumeHeldThreatIfActive()) {
            return (context.getHealthRatio() <= context.getRetreatThreshold())
                    ? ReflexState.LOW_HEALTH_RETREAT
                    : context.getTracker().lastThreatReflex;
        }
        return ReflexState.NONE;
    }
}
