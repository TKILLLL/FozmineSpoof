package org.phantam.fozminespoofcore.ai.executor.reflex;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter;
import org.phantam.fozminespoofcore.ai.model.DirtyBotNotifier;
import org.phantam.fozminespoofcore.ai.model.ReflexState;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Per-tick evaluation context shared across ordered {@link ReflexRule} instances.
 */
public class ReflexContext {

    public static final int UNSTUCK_WINDOW_TICKS = 25;
    public static final double UNSTUCK_MIN_DISPLACEMENT = 0.25;
    public static final double THREAT_SCAN_RADIUS = 8.0;
    public static final double AMBUSH_HOSTILE_RADIUS = 4.5;
    public static final int STEEP_DROP_SCAN_DEPTH = 3;
    public static final int THREAT_HOLD_TICKS = 30;

    public static final class ReflexTracker {
        public final Deque<double[]> positions = new ArrayDeque<>(UNSTUCK_WINDOW_TICKS + 1);
        public int threatHoldTicks = 0;
        public ReflexState lastThreatReflex = ReflexState.NONE;

        public void resetWindow() {
            positions.clear();
        }
    }

    private final Player bot;
    private final UUID botId;
    private final Location location;
    private final double healthRatio;
    private final double retreatThreshold;
    private final boolean inBotWorld;
    private final boolean tryingToMove;
    private final boolean stayInsideLoadedChunks;
    private final BotWorldAdapter worldAdapter;
    private final BotActionExecutor executor;
    private final DirtyBotNotifier dirtyBotNotifier;
    private final Predicate<UUID> activeBotPredicate;
    private final ReflexTracker tracker;

    private boolean threatScanned = false;
    private Entity cachedNearestThreat;

    public ReflexContext(Player bot,
                         Location location,
                         double healthRatio,
                         double retreatThreshold,
                         boolean inBotWorld,
                         boolean tryingToMove,
                         boolean stayInsideLoadedChunks,
                         BotWorldAdapter worldAdapter,
                         BotActionExecutor executor,
                         DirtyBotNotifier dirtyBotNotifier,
                         Predicate<UUID> activeBotPredicate,
                         ReflexTracker tracker) {
        this.bot = bot;
        this.botId = bot != null ? bot.getUniqueId() : null;
        this.location = location;
        this.healthRatio = healthRatio;
        this.retreatThreshold = retreatThreshold;
        this.inBotWorld = inBotWorld;
        this.tryingToMove = tryingToMove;
        this.stayInsideLoadedChunks = stayInsideLoadedChunks;
        this.worldAdapter = worldAdapter;
        this.executor = executor;
        this.dirtyBotNotifier = dirtyBotNotifier;
        this.activeBotPredicate = activeBotPredicate;
        this.tracker = tracker != null ? tracker : new ReflexTracker();
    }

    public Player getBot() { return bot; }
    public UUID getBotId() { return botId; }
    public Location getLocation() { return location; }
    public double getHealthRatio() { return healthRatio; }
    public double getRetreatThreshold() { return retreatThreshold; }
    public boolean isInBotWorld() { return inBotWorld; }
    public boolean isTryingToMove() { return tryingToMove; }
    public boolean isStayInsideLoadedChunks() { return stayInsideLoadedChunks; }
    public BotWorldAdapter getWorldAdapter() { return worldAdapter; }
    public BotActionExecutor getExecutor() { return executor; }
    public ReflexTracker getTracker() { return tracker; }

    /**
     * Scans nearby entities once per evaluation tick and caches the nearest living threat.
     */
    public Entity getNearestThreat() {
        if (threatScanned) {
            return cachedNearestThreat;
        }
        threatScanned = true;
        if (bot == null || location == null || worldAdapter == null) {
            return null;
        }
        List<Entity> nearby = worldAdapter.getNearbyEntities(bot, THREAT_SCAN_RADIUS, 4.0, THREAT_SCAN_RADIUS);
        if (nearby == null || nearby.isEmpty()) {
            return null;
        }
        Entity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Entity entity : nearby) {
            if (entity == null || entity.getUniqueId().equals(botId) || !entity.isValid() || entity.isDead()) {
                continue;
            }
            if (entity instanceof Monster || (entity instanceof Player && !isTrackedActiveBot(entity.getUniqueId()))) {
                double distSq = location.distanceSquared(entity.getLocation());
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    best = entity;
                }
            }
        }
        cachedNearestThreat = best;
        return best;
    }

    /**
     * Triggers {@link ReflexState#LOW_HEALTH_RETREAT} or {@link ReflexState#AMBUSHED},
     * interrupts the executor into {@code FLEE} if not already defensive, and marks the bot dirty once per transition.
     */
    public ReflexState triggerThreatReflex(Entity threatSource, String reasonPrefix) {
        if (bot == null) {
            return ReflexState.NONE;
        }
        ReflexState nextReflex = (healthRatio <= retreatThreshold)
                ? ReflexState.LOW_HEALTH_RETREAT
                : ReflexState.AMBUSHED;

        boolean wasAlreadyRetreating = tracker.threatHoldTicks > 0 && tracker.lastThreatReflex == nextReflex;
        tracker.threatHoldTicks = THREAT_HOLD_TICKS;
        tracker.lastThreatReflex = nextReflex;

        if (executor != null) {
            Location threatLoc = (threatSource != null)
                    ? threatSource.getLocation()
                    : (worldAdapter != null ? worldAdapter.getLocation(bot) : location);
            executor.interruptForReflex(bot, nextReflex, threatLoc);
        }

        if (dirtyBotNotifier != null && !wasAlreadyRetreating) {
            String reason = (reasonPrefix != null && !reasonPrefix.isBlank())
                    ? reasonPrefix + ":" + nextReflex.name()
                    : nextReflex.name();
            dirtyBotNotifier.markDirty(bot, reason);
        }
        return nextReflex;
    }

    /**
     * Checks held threat decay when no immediate threat is within scan radius.
     */
    public boolean consumeHeldThreatIfActive() {
        if (tracker.threatHoldTicks <= 0) {
            return false;
        }
        if (executor != null && !executor.isInDefensiveState(botId)) {
            tracker.threatHoldTicks = 0;
            return false;
        }
        tracker.threatHoldTicks--;
        return true;
    }

    public static boolean isBlockChunkLoaded(BotWorldAdapter worldAdapter,
                                             World world,
                                             int blockX,
                                             int blockZ,
                                             boolean stayInsideLoadedChunks) {
        if (world == null || !stayInsideLoadedChunks || worldAdapter == null) {
            return true;
        }
        return worldAdapter.isChunkLoaded(world, blockX >> 4, blockZ >> 4);
    }

    public static int[] stepAheadOffset(float yawDeg, double distance) {
        double rad = Math.toRadians(yawDeg);
        int dx = (int) Math.round(-Math.sin(rad) * distance);
        int dz = (int) Math.round(Math.cos(rad) * distance);
        return new int[]{dx, dz};
    }

    private boolean isTrackedActiveBot(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        return activeBotPredicate == null || activeBotPredicate.test(uuid);
    }
}
