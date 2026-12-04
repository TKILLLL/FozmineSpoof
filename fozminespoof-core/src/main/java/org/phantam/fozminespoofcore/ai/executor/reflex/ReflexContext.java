package org.phantam.fozminespoofcore.ai.executor.reflex;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.executor.equipment.EquipmentScorer;
import org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter;
import org.phantam.fozminespoofcore.ai.model.DirtyBotNotifier;
import org.phantam.fozminespoofcore.ai.model.ReflexState;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;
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
    public static final int THREAT_RETRIGGER_COOLDOWN_TICKS = 20;
    public static final long THREAT_RETRIGGER_COOLDOWN_MS = 1000L;
    public static final int HAZARD_COOLDOWN_TICKS = 15;

    public static final class ReflexTracker {
        public final Deque<double[]> positions = new ArrayDeque<>(UNSTUCK_WINDOW_TICKS + 1);
        public int threatHoldTicks = 0;
        public int threatCooldownTicks = 0;
        public int hazardCooldownTicks = 0;
        public long lastThreatTriggerMs = 0L;
        public double lastThreatHealthRatio = 1.0;
        public ReflexState lastThreatReflex = ReflexState.NONE;

        public void resetWindow() {
            positions.clear();
        }

        public void tickCooldown() {
            if (threatCooldownTicks > 0) {
                threatCooldownTicks--;
                if (threatCooldownTicks == 0) {
                    lastThreatTriggerMs = 0L;
                }
            }
            if (hazardCooldownTicks > 0) {
                hazardCooldownTicks--;
            }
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
    private final boolean airborne;
    private final BotWorldAdapter worldAdapter;
    private final BotActionExecutor executor;
    private final DirtyBotNotifier dirtyBotNotifier;
    private final Predicate<UUID> activeBotPredicate;
    private final ReflexTracker tracker;
    private final LongSupplier clockMs;
    private final AiBehaviorConfig config;

    private boolean threatScanned = false;
    private Entity cachedNearestThreat;
    private boolean threatTriggerSuppressed = false;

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
        this(bot, location, healthRatio, retreatThreshold, inBotWorld, tryingToMove, stayInsideLoadedChunks,
                worldAdapter, executor, dirtyBotNotifier, activeBotPredicate, tracker, System::currentTimeMillis);
    }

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
                         ReflexTracker tracker,
                         LongSupplier clockMs) {
        this(bot, location, healthRatio, retreatThreshold, inBotWorld, tryingToMove, stayInsideLoadedChunks,
                false, worldAdapter, executor, dirtyBotNotifier, activeBotPredicate, tracker, clockMs, null);
    }

    public ReflexContext(Player bot,
                         Location location,
                         double healthRatio,
                         double retreatThreshold,
                         boolean inBotWorld,
                         boolean tryingToMove,
                         boolean stayInsideLoadedChunks,
                         boolean airborne,
                         BotWorldAdapter worldAdapter,
                         BotActionExecutor executor,
                         DirtyBotNotifier dirtyBotNotifier,
                         Predicate<UUID> activeBotPredicate,
                         ReflexTracker tracker,
                         LongSupplier clockMs,
                         AiBehaviorConfig config) {
        this.bot = bot;
        this.botId = bot != null ? bot.getUniqueId() : null;
        this.location = location;
        this.healthRatio = healthRatio;
        this.retreatThreshold = retreatThreshold;
        this.inBotWorld = inBotWorld;
        this.tryingToMove = tryingToMove;
        this.stayInsideLoadedChunks = stayInsideLoadedChunks;
        this.airborne = airborne;
        this.worldAdapter = worldAdapter;
        this.executor = executor;
        this.dirtyBotNotifier = dirtyBotNotifier;
        this.activeBotPredicate = activeBotPredicate;
        this.tracker = tracker != null ? tracker : new ReflexTracker();
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
        this.config = config;
    }

    public Player getBot() { return bot; }
    public UUID getBotId() { return botId; }
    public Location getLocation() { return location; }
    public double getHealthRatio() { return healthRatio; }
    public double getRetreatThreshold() { return retreatThreshold; }
    public boolean isInBotWorld() { return inBotWorld; }
    public boolean isTryingToMove() { return tryingToMove; }
    public boolean isStayInsideLoadedChunks() { return stayInsideLoadedChunks; }
    public boolean isAirborne() { return airborne; }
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
            if (isInvulnerableAttacker(entity)) {
                continue;
            }
            Location entityLoc = entity.getLocation();
            if (entityLoc == null || !Objects.equals(location.getWorld(), entityLoc.getWorld())) {
                continue;
            }
            if (entity instanceof Monster || (entity instanceof Player && !isTrackedActiveBot(entity.getUniqueId()))) {
                double distSq = location.distanceSquared(entityLoc);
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
     * Enforces a per-bot re-trigger cooldown while already in a defensive/fleeing state unless health dropped further.
     */
    public ReflexState triggerThreatReflex(Entity threatSource, String reasonPrefix) {
        if (bot == null) {
            return ReflexState.NONE;
        }
        ReflexState nextReflex = (healthRatio <= retreatThreshold)
                ? ReflexState.LOW_HEALTH_RETREAT
                : ReflexState.AMBUSHED;

        long nowMs = clockMs.getAsLong();
        if (tracker.lastThreatTriggerMs > 0L
                && (nowMs - tracker.lastThreatTriggerMs) >= THREAT_RETRIGGER_COOLDOWN_MS) {
            tracker.threatCooldownTicks = 0;
        }

        boolean alreadyDefensive = executor != null && executor.isInDefensiveState(botId);
        boolean healthDropped = healthRatio < tracker.lastThreatHealthRatio - 1e-6;
        boolean onCooldown = alreadyDefensive
                && !healthDropped
                && (tracker.threatCooldownTicks > 0
                || (tracker.lastThreatTriggerMs > 0L
                && (nowMs - tracker.lastThreatTriggerMs) < THREAT_RETRIGGER_COOLDOWN_MS));
        if (onCooldown) {
            threatTriggerSuppressed = true;
            return nextReflex;
        }

        threatTriggerSuppressed = false;
        boolean wasAlreadyRetreating = tracker.threatHoldTicks > 0 && tracker.lastThreatReflex == nextReflex;
        tracker.threatHoldTicks = THREAT_HOLD_TICKS;
        tracker.threatCooldownTicks = THREAT_RETRIGGER_COOLDOWN_TICKS;
        tracker.lastThreatTriggerMs = nowMs;
        tracker.lastThreatHealthRatio = healthRatio;
        tracker.lastThreatReflex = nextReflex;

        if (executor != null) {
            Location threatLoc = (threatSource != null)
                    ? threatSource.getLocation()
                    : (worldAdapter != null ? worldAdapter.getLocation(bot) : location);
            boolean counter = shouldCounterAttack(threatSource, threatLoc, nextReflex, reasonPrefix);
            executor.interruptForReflex(bot, nextReflex, threatSource, threatLoc, counter);
        }

        if (dirtyBotNotifier != null && !wasAlreadyRetreating) {
            String reason = (reasonPrefix != null && !reasonPrefix.isBlank())
                    ? reasonPrefix + ":" + nextReflex.name()
                    : nextReflex.name();
            dirtyBotNotifier.markDirty(bot, reason);
        }
        return nextReflex;
    }

    public boolean wasThreatTriggerSuppressed() {
        return threatTriggerSuppressed;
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

    /**
     * Returns {@code true} if {@code entity} cannot or should not be counter-attacked
     * (e.g., {@code isInvulnerable()}, or a {@link Player} in {@link GameMode#CREATIVE} or {@link GameMode#SPECTATOR}).
     */
    public static boolean isInvulnerableAttacker(Entity entity) {
        if (entity == null) {
            return false;
        }
        if (entity.isInvulnerable()) {
            return true;
        }
        if (entity instanceof Player player) {
            GameMode mode = player.getGameMode();
            return mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR;
        }
        return false;
    }

    private boolean shouldCounterAttack(Entity threatSource,
                                        Location threatLoc,
                                        ReflexState nextReflex,
                                        String reasonPrefix) {
        if (nextReflex != ReflexState.AMBUSHED || threatSource == null) {
            return false;
        }
        if (isInvulnerableAttacker(threatSource)) {
            return false;
        }
        if (reasonPrefix == null || !reasonPrefix.contains("damaged_by_entity")) {
            return false;
        }
        if (healthRatio <= retreatThreshold + 0.25) {
            return false;
        }
        if (!threatSource.isValid() || threatSource.isDead() || Objects.equals(botId, threatSource.getUniqueId())) {
            return false;
        }
        AiBehaviorConfig cfg = (config != null) ? config : (executor != null ? executor.getConfig() : null);
        if (cfg != null && !cfg.isAllowCombatDamage()) {
            return false;
        }
        if (cfg != null && !cfg.isEnableMobTargeting() && !(threatSource instanceof Player)) {
            return false;
        }
        if (location == null || threatLoc == null || !Objects.equals(location.getWorld(), threatLoc.getWorld())) {
            return false;
        }
        if (location.distanceSquared(threatLoc) > 64.0) {
            return false;
        }
        if (hasWeaponInInventory(bot)) {
            return true;
        }
        double combatWeight = (cfg != null) ? cfg.getCombatWeight() : 1.0;
        double fleeWeight = (cfg != null) ? cfg.getFleeWeight() : 1.0;
        return combatWeight >= fleeWeight;
    }

    private static boolean hasWeaponInInventory(Player bot) {
        if (bot == null) {
            return false;
        }
        try {
            PlayerInventory inv = bot.getInventory();
            if (inv == null) {
                return false;
            }
            int limit = inv.getSize() > 0 ? Math.min(36, inv.getSize()) : 36;
            for (int slot = 0; slot < limit; slot++) {
                ItemStack stack = inv.getItem(slot);
                if (EquipmentScorer.scoreWeapon(stack) > 0.0) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }

    private boolean isTrackedActiveBot(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        return activeBotPredicate == null || activeBotPredicate.test(uuid);
    }
}
