package org.phantam.fozminespoofcore.ai.executor;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.projectiles.ProjectileSource;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.DirtyBotNotifier;
import org.phantam.fozminespoofcore.ai.model.ProfileProvider;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Main-thread per-tick reflex monitor and damage listener that runs before
 * {@link BotActionExecutor#tickBot(Player)}.
 */
public class BotReflexMonitor implements Listener {

    static final int UNSTUCK_WINDOW_TICKS = 25;
    static final double UNSTUCK_MIN_DISPLACEMENT = 0.25;
    static final double THREAT_SCAN_RADIUS = 8.0;
    static final double AMBUSH_HOSTILE_RADIUS = 4.5;
    static final int STEEP_DROP_SCAN_DEPTH = 3;
    static final int THREAT_HOLD_TICKS = 30;

    private final AiBehaviorConfig config;
    private final ProfileProvider profileProvider;
    private final DirtyBotNotifier dirtyBotNotifier;
    private final BotActionExecutor executor;
    private final BotActionExecutor.BotWorldAdapter worldAdapter;
    private final Predicate<UUID> activeBotPredicate;
    private final ConcurrentHashMap<UUID, ReflexTracker> trackers = new ConcurrentHashMap<>();

    public BotReflexMonitor(AiBehaviorConfig config,
                            ProfileProvider profileProvider,
                            DirtyBotNotifier dirtyBotNotifier,
                            BotActionExecutor executor) {
        this(config, profileProvider, dirtyBotNotifier, executor,
                executor != null ? executor.getWorldAdapter() : new BotActionExecutor.BukkitBotWorldAdapter(),
                null);
    }

    public BotReflexMonitor(AiBehaviorConfig config,
                            ProfileProvider profileProvider,
                            DirtyBotNotifier dirtyBotNotifier,
                            BotActionExecutor executor,
                            BotActionExecutor.BotWorldAdapter worldAdapter,
                            Predicate<UUID> activeBotPredicate) {
        this.config = config;
        this.profileProvider = profileProvider;
        this.dirtyBotNotifier = dirtyBotNotifier;
        this.executor = executor;
        this.worldAdapter = (worldAdapter != null)
                ? worldAdapter
                : (executor != null ? executor.getWorldAdapter() : new BotActionExecutor.BukkitBotWorldAdapter());
        this.activeBotPredicate = activeBotPredicate;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (event == null || !(event.getEntity() instanceof Player victim)) {
            return;
        }
        if (!isTrackedActiveBot(victim.getUniqueId())) {
            return;
        }

        Entity attacker = resolveAttacker(event.getDamager());
        double healthRatio = computePostDamageHealthRatio(victim, event.getFinalDamage());
        triggerThreatReflex(victim, attacker, healthRatio, "damaged_by_entity");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event != null && event.getPlayer() != null) {
            removeBot(event.getPlayer().getUniqueId());
        }
    }

    public void evaluateAll(Collection<? extends Player> bots) {
        if (bots == null || bots.isEmpty()) {
            return;
        }
        for (Player bot : bots) {
            if (bot != null) {
                evaluateBot(bot);
            }
        }
    }

    /**
     * Evaluates all tick-level reflexes for {@code bot} and updates {@link BotActionExecutor} before ticking motion.
     */
    public ReflexState evaluateBot(Player bot) {
        if (bot == null || !worldAdapter.isBotAliveAndOnline(bot)) {
            return ReflexState.NONE;
        }
        UUID botId = bot.getUniqueId();
        Location loc = worldAdapter.getLocation(bot);
        if (loc == null) {
            return ReflexState.NONE;
        }

        ReflexTracker tracker = trackers.computeIfAbsent(botId, ignored -> new ReflexTracker());
        double retreatThreshold = currentProfile().getRetreatHealthThreshold();
        double healthRatio = worldAdapter.getHealthRatio(bot);

        // 1. Threat / ambush / low-health retreat scan
        Entity nearestThreat = findNearestThreat(bot, loc);
        if (nearestThreat != null) {
            double distSq = loc.distanceSquared(nearestThreat.getLocation());
            boolean lowHealth = healthRatio <= retreatThreshold;
            boolean closeHostile = (nearestThreat instanceof Monster) && distSq <= AMBUSH_HOSTILE_RADIUS * AMBUSH_HOSTILE_RADIUS;
            if (lowHealth || closeHostile) {
                return triggerThreatReflex(bot, nearestThreat, healthRatio,
                        lowHealth ? "low_health_retreat" : "hostile_ambush");
            }
        }
        if (tracker.threatHoldTicks > 0) {
            if (executor != null && !executor.isInDefensiveState(botId)) {
                tracker.threatHoldTicks = 0;
            } else {
                tracker.threatHoldTicks--;
                ReflexState held = (healthRatio <= retreatThreshold)
                        ? ReflexState.LOW_HEALTH_RETREAT
                        : tracker.lastThreatReflex;
                setExecutorReflex(botId, held);
                return held;
            }
        }

        // 2. Water immersion -> SWIMMING
        if (isWaterImmersed(loc)) {
            tracker.resetWindow();
            setExecutorReflex(botId, ReflexState.SWIMMING);
            return ReflexState.SWIMMING;
        }

        // 3. Lava / fire / steep drop ahead -> AVOID_HAZARD
        boolean inBotWorld = executor != null && executor.isInBotWorld(bot);
        if (hasHazardAhead(loc, inBotWorld)) {
            tracker.resetWindow();
            setExecutorReflex(botId, ReflexState.AVOID_HAZARD);
            return ReflexState.AVOID_HAZARD;
        }

        // 4. Rolling displacement < 0.25 blocks over 25 ticks while trying to move -> UNSTUCK
        boolean tryingToMove = executor != null && executor.isTryingToMove(botId);
        if (recordAndCheckUnstuck(tracker, loc, tryingToMove)) {
            setExecutorReflex(botId, ReflexState.UNSTUCK);
            return ReflexState.UNSTUCK;
        }

        // 5. 1-block solid obstacle ahead with 2-block passable headroom -> STEP_JUMP
        if (hasStepJumpObstacleAhead(loc)) {
            setExecutorReflex(botId, ReflexState.STEP_JUMP);
            return ReflexState.STEP_JUMP;
        }

        setExecutorReflex(botId, ReflexState.NONE);
        return ReflexState.NONE;
    }

    /**
     * Pure/adapter-backed helper for triggering ambush / low-health retreat evaluation deterministically.
     */
    public ReflexState triggerThreatReflex(Player bot, Entity threatSource, double healthRatio, String reasonPrefix) {
        if (bot == null) {
            return ReflexState.NONE;
        }
        UUID botId = bot.getUniqueId();
        double retreatThreshold = currentProfile().getRetreatHealthThreshold();
        ReflexState nextReflex = (healthRatio <= retreatThreshold)
                ? ReflexState.LOW_HEALTH_RETREAT
                : ReflexState.AMBUSHED;

        ReflexTracker tracker = trackers.computeIfAbsent(botId, ignored -> new ReflexTracker());
        boolean wasAlreadyRetreating = tracker.threatHoldTicks > 0 && tracker.lastThreatReflex == nextReflex;
        tracker.threatHoldTicks = THREAT_HOLD_TICKS;
        tracker.lastThreatReflex = nextReflex;

        if (executor != null) {
            if (!executor.isInDefensiveState(botId)) {
                Location threatLoc = (threatSource != null) ? threatSource.getLocation() : worldAdapter.getLocation(bot);
                executor.flee(bot, threatLoc);
            }
            executor.setReflexState(botId, nextReflex);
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
     * Evaluates whether the bot is immersed in water at feet or eye/body level.
     */
    public boolean isWaterImmersed(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return false;
        }
        World world = loc.getWorld();
        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();
        return worldAdapter.isWater(world, bx, by, bz) || worldAdapter.isWater(world, bx, by + 1, bz);
    }

    /**
     * Evaluates whether a 1-block solid obstacle lies ahead with 2-block passable headroom.
     */
    public boolean hasStepJumpObstacleAhead(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return false;
        }
        World world = loc.getWorld();
        int curX = loc.getBlockX();
        int curY = loc.getBlockY();
        int curZ = loc.getBlockZ();

        int[] ahead = stepAheadOffset(loc.getYaw(), 1.0);
        int ax = curX + ahead[0];
        int az = curZ + ahead[1];
        if (ax == curX && az == curZ) {
            return false;
        }

        return worldAdapter.isSolidBlock(world, ax, curY, az)
                && worldAdapter.isPassableBlock(world, ax, curY + 1, az)
                && worldAdapter.isPassableBlock(world, ax, curY + 2, az)
                && worldAdapter.isPassableBlock(world, curX, curY + 2, curZ);
    }

    /**
     * Evaluates whether lava/fire or a steep drop (>3 blocks without water/solid floor) lies immediately ahead.
     */
    public boolean hasHazardAhead(Location loc, boolean inBotWorld) {
        if (loc == null || loc.getWorld() == null) {
            return false;
        }
        World world = loc.getWorld();
        int curX = loc.getBlockX();
        int curY = loc.getBlockY();
        int curZ = loc.getBlockZ();

        int[] ahead = stepAheadOffset(loc.getYaw(), 1.0);
        int ax = curX + ahead[0];
        int az = curZ + ahead[1];

        if (worldAdapter.isHazardBlock(world, ax, curY, az)
                || worldAdapter.isHazardBlock(world, ax, curY - 1, az)
                || worldAdapter.isHazardBlock(world, ax, curY + 1, az)
                || worldAdapter.isHazardBlock(world, curX, curY, curZ)
                || worldAdapter.isHazardBlock(world, curX, curY - 1, curZ)) {
            return true;
        }

        if (inBotWorld) {
            return false;
        }

        // Steep drop check: if 1 block ahead is passable at feet and has no solid/water support within 3 blocks down
        if (worldAdapter.isPassableBlock(world, ax, curY, az) && !worldAdapter.isWater(world, ax, curY, az)) {
            for (int depth = 1; depth <= STEEP_DROP_SCAN_DEPTH; depth++) {
                int checkY = curY - depth;
                if (worldAdapter.isSolidBlock(world, ax, checkY, az)
                        || worldAdapter.isWater(world, ax, checkY, az)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * Records a moving tick position and returns {@code true} if horizontal displacement over the
     * 25-tick rolling window is strictly below {@code 0.25} blocks.
     */
    public boolean recordAndCheckUnstuck(UUID botId, Location loc, boolean tryingToMove) {
        if (botId == null || loc == null) {
            return false;
        }
        ReflexTracker tracker = trackers.computeIfAbsent(botId, ignored -> new ReflexTracker());
        return recordAndCheckUnstuck(tracker, loc, tryingToMove);
    }

    private boolean recordAndCheckUnstuck(ReflexTracker tracker, Location loc, boolean tryingToMove) {
        if (!tryingToMove) {
            tracker.resetWindow();
            return false;
        }
        tracker.positions.addLast(new double[]{loc.getX(), loc.getY(), loc.getZ()});
        while (tracker.positions.size() > UNSTUCK_WINDOW_TICKS) {
            tracker.positions.pollFirst();
        }
        if (tracker.positions.size() < UNSTUCK_WINDOW_TICKS) {
            return false;
        }
        double[] oldest = tracker.positions.peekFirst();
        if (oldest == null) {
            return false;
        }
        double displacement = Math.hypot(loc.getX() - oldest[0], loc.getZ() - oldest[2]);
        if (displacement < UNSTUCK_MIN_DISPLACEMENT) {
            tracker.resetWindow();
            return true;
        }
        return false;
    }

    public void removeBot(UUID botId) {
        if (botId != null) {
            trackers.remove(botId);
        }
    }

    public void clearAll() {
        trackers.clear();
    }

    private Entity findNearestThreat(Player bot, Location botLoc) {
        List<Entity> nearby = worldAdapter.getNearbyEntities(bot, THREAT_SCAN_RADIUS, 4.0, THREAT_SCAN_RADIUS);
        if (nearby == null || nearby.isEmpty()) {
            return null;
        }
        Entity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Entity entity : nearby) {
            if (entity == null || entity.getUniqueId().equals(bot.getUniqueId()) || !entity.isValid() || entity.isDead()) {
                continue;
            }
            if (entity instanceof Monster || (entity instanceof Player && !isTrackedActiveBot(entity.getUniqueId()))) {
                double distSq = botLoc.distanceSquared(entity.getLocation());
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    best = entity;
                }
            }
        }
        return best;
    }

    private boolean isTrackedActiveBot(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        if (activeBotPredicate != null) {
            return activeBotPredicate.test(uuid);
        }
        return true;
    }

    private Entity resolveAttacker(Entity damager) {
        if (damager instanceof Projectile projectile) {
            ProjectileSource shooter = projectile.getShooter();
            if (shooter instanceof Entity shooterEntity) {
                return shooterEntity;
            }
        }
        return damager;
    }

    private double computePostDamageHealthRatio(Player victim, double finalDamage) {
        double currentRatio = worldAdapter.getHealthRatio(victim);
        double maxHealth = 20.0;
        if (victim.getAttribute(org.bukkit.attribute.Attribute.GENERIC_MAX_HEALTH) != null) {
            double attrMax = victim.getAttribute(org.bukkit.attribute.Attribute.GENERIC_MAX_HEALTH).getValue();
            if (attrMax > 0.0) {
                maxHealth = attrMax;
            }
        }
        double currentHealth = currentRatio * maxHealth;
        double postHealth = Math.max(0.0, currentHealth - Math.max(0.0, finalDamage));
        return Math.max(0.0, Math.min(1.0, postHealth / maxHealth));
    }

    private void setExecutorReflex(UUID botId, ReflexState state) {
        if (executor != null) {
            executor.setReflexState(botId, state);
        }
    }

    private ServerBehaviorProfile currentProfile() {
        ServerBehaviorProfile profile = (profileProvider != null) ? profileProvider.getCurrentProfile() : null;
        return (profile != null) ? profile.validated() : ServerBehaviorProfile.coldStartDefault();
    }

    private static int[] stepAheadOffset(float yawDeg, double distance) {
        double rad = Math.toRadians(yawDeg);
        int dx = (int) Math.round(-Math.sin(rad) * distance);
        int dz = (int) Math.round(Math.cos(rad) * distance);
        return new int[]{dx, dz};
    }

    private static final class ReflexTracker {
        final Deque<double[]> positions = new ArrayDeque<>(UNSTUCK_WINDOW_TICKS + 1);
        int threatHoldTicks = 0;
        ReflexState lastThreatReflex = ReflexState.NONE;

        void resetWindow() {
            positions.clear();
        }
    }
}
