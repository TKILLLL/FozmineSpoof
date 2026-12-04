package org.phantam.fozminespoofcore.ai.executor;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.projectiles.ProjectileSource;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.executor.reflex.AmbushedReflexRule;
import org.phantam.fozminespoofcore.ai.executor.reflex.HazardAvoidanceReflexRule;
import org.phantam.fozminespoofcore.ai.executor.reflex.LowHealthRetreatReflexRule;
import org.phantam.fozminespoofcore.ai.executor.reflex.ReflexContext;
import org.phantam.fozminespoofcore.ai.executor.reflex.ReflexRule;
import org.phantam.fozminespoofcore.ai.executor.reflex.StepJumpAndUnstuckReflexRule;
import org.phantam.fozminespoofcore.ai.executor.reflex.SwimmingReflexRule;
import org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter;
import org.phantam.fozminespoofcore.ai.executor.world.BukkitBotWorldAdapter;
import org.phantam.fozminespoofcore.ai.model.DirtyBotNotifier;
import org.phantam.fozminespoofcore.ai.model.ProfileProvider;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.logging.Logger;

/**
 * Main-thread per-tick reflex monitor and damage listener that evaluates priority-ordered
 * {@link ReflexRule} strategies before {@link BotActionExecutor#tickBot(Player)}.
 */
public class BotReflexMonitor implements Listener {

    static final int UNSTUCK_WINDOW_TICKS = ReflexContext.UNSTUCK_WINDOW_TICKS;
    static final double UNSTUCK_MIN_DISPLACEMENT = ReflexContext.UNSTUCK_MIN_DISPLACEMENT;
    static final double THREAT_SCAN_RADIUS = ReflexContext.THREAT_SCAN_RADIUS;
    static final double AMBUSH_HOSTILE_RADIUS = ReflexContext.AMBUSH_HOSTILE_RADIUS;
    static final int STEEP_DROP_SCAN_DEPTH = ReflexContext.STEEP_DROP_SCAN_DEPTH;
    static final int THREAT_HOLD_TICKS = ReflexContext.THREAT_HOLD_TICKS;

    private final AiBehaviorConfig config;
    private final ProfileProvider profileProvider;
    private final DirtyBotNotifier dirtyBotNotifier;
    private final BotActionExecutor executor;
    private final BotWorldAdapter worldAdapter;
    private final Predicate<UUID> activeBotPredicate;
    private final List<ReflexRule> rules;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, ReflexContext.ReflexTracker> trackers = new ConcurrentHashMap<>();

    public BotReflexMonitor(AiBehaviorConfig config,
                            ProfileProvider profileProvider,
                            DirtyBotNotifier dirtyBotNotifier,
                            BotActionExecutor executor) {
        this(config, profileProvider, dirtyBotNotifier, executor, (Logger) null);
    }

    public BotReflexMonitor(AiBehaviorConfig config,
                            ProfileProvider profileProvider,
                            DirtyBotNotifier dirtyBotNotifier,
                            BotActionExecutor executor,
                            Logger logger) {
        this(config, profileProvider, dirtyBotNotifier, executor,
                executor != null ? (BotWorldAdapter) executor.getWorldAdapter() : new BukkitBotWorldAdapter(),
                null,
                null,
                logger);
    }

    public BotReflexMonitor(AiBehaviorConfig config,
                            ProfileProvider profileProvider,
                            DirtyBotNotifier dirtyBotNotifier,
                            BotActionExecutor executor,
                            BotActionExecutor.BotWorldAdapter worldAdapter,
                            Predicate<UUID> activeBotPredicate) {
        this(config, profileProvider, dirtyBotNotifier, executor, (BotWorldAdapter) worldAdapter, activeBotPredicate, null, null);
    }

    public BotReflexMonitor(AiBehaviorConfig config,
                            ProfileProvider profileProvider,
                            DirtyBotNotifier dirtyBotNotifier,
                            BotActionExecutor executor,
                            BotWorldAdapter worldAdapter,
                            Predicate<UUID> activeBotPredicate,
                            Logger logger) {
        this(config, profileProvider, dirtyBotNotifier, executor, worldAdapter, activeBotPredicate, null, logger);
    }

    public BotReflexMonitor(AiBehaviorConfig config,
                            ProfileProvider profileProvider,
                            DirtyBotNotifier dirtyBotNotifier,
                            BotActionExecutor executor,
                            BotWorldAdapter worldAdapter,
                            Predicate<UUID> activeBotPredicate,
                            List<ReflexRule> customRules) {
        this(config, profileProvider, dirtyBotNotifier, executor, worldAdapter, activeBotPredicate, customRules, null);
    }

    public BotReflexMonitor(AiBehaviorConfig config,
                            ProfileProvider profileProvider,
                            DirtyBotNotifier dirtyBotNotifier,
                            BotActionExecutor executor,
                            BotWorldAdapter worldAdapter,
                            Predicate<UUID> activeBotPredicate,
                            List<ReflexRule> customRules,
                            Logger logger) {
        this.config = config;
        this.profileProvider = profileProvider;
        this.dirtyBotNotifier = dirtyBotNotifier;
        this.executor = executor;
        this.worldAdapter = (worldAdapter != null)
                ? worldAdapter
                : (executor != null ? executor.getWorldAdapter() : new BukkitBotWorldAdapter());
        this.activeBotPredicate = activeBotPredicate;
        this.logger = logger != null ? logger : Logger.getLogger(BotReflexMonitor.class.getName());
        this.rules = sortRules(customRules != null && !customRules.isEmpty() ? customRules : defaultRules());
    }

    public List<ReflexRule> getRules() {
        return rules;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (event == null || !(event.getEntity() instanceof Player victim)) {
            return;
        }
        if (!isTrackedActiveBot(victim.getUniqueId()) || !worldAdapter.isBotAliveAndOnline(victim)) {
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
     * Evaluates all ordered {@link ReflexRule} strategies for {@code bot} and updates {@link BotActionExecutor}.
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

        ReflexContext.ReflexTracker tracker = trackers.computeIfAbsent(botId, ignored -> new ReflexContext.ReflexTracker());
        tracker.tickCooldown();
        double retreatThreshold = currentProfile().getRetreatHealthThreshold();
        double healthRatio = worldAdapter.getHealthRatio(bot);
        boolean inBotWorld = executor != null && executor.isInBotWorld(bot);
        boolean tryingToMove = executor != null && executor.isTryingToMove(botId);
        boolean stayInsideLoadedChunks = shouldStayInsideLoadedChunks();
        boolean airborne = isAirborne(bot, botId);

        ReflexContext context = new ReflexContext(
                bot,
                loc,
                healthRatio,
                retreatThreshold,
                inBotWorld,
                tryingToMove,
                stayInsideLoadedChunks,
                airborne,
                worldAdapter,
                executor,
                dirtyBotNotifier,
                activeBotPredicate,
                tracker,
                System::currentTimeMillis,
                config
        );

        ReflexState previous = executor != null ? executor.getCurrentReflexState(botId) : ReflexState.NONE;
        ReflexState triggered = ReflexState.NONE;
        for (ReflexRule rule : rules) {
            ReflexState result = rule.evaluate(context);
            if (result != null && result != ReflexState.NONE) {
                triggered = result;
                break;
            }
        }

        setExecutorReflex(botId, triggered);
        if (triggered != ReflexState.NONE && triggered != previous && !context.wasThreatTriggerSuppressed()) {
            AiDebugTracer.trace(AiDebugTracer.Category.REFLEX, logger,
                    "Bot %s reflex triggered: %s (hp=%.2f)", bot.getName(), triggered.name(), healthRatio);
        }
        return triggered;
    }

    /**
     * Pure/adapter-backed helper for triggering ambush / low-health retreat evaluation deterministically.
     */
    public ReflexState triggerThreatReflex(Player bot, Entity threatSource, double healthRatio, String reasonPrefix) {
        if (bot == null || !worldAdapter.isBotAliveAndOnline(bot)) {
            return ReflexState.NONE;
        }
        UUID botId = bot.getUniqueId();
        ReflexContext.ReflexTracker tracker = trackers.computeIfAbsent(botId, ignored -> new ReflexContext.ReflexTracker());
        double retreatThreshold = currentProfile().getRetreatHealthThreshold();
        Location loc = worldAdapter.getLocation(bot);

        ReflexContext context = new ReflexContext(
                bot,
                loc,
                healthRatio,
                retreatThreshold,
                executor != null && executor.isInBotWorld(bot),
                executor != null && executor.isTryingToMove(botId),
                shouldStayInsideLoadedChunks(),
                isAirborne(bot, botId),
                worldAdapter,
                executor,
                dirtyBotNotifier,
                activeBotPredicate,
                tracker,
                System::currentTimeMillis,
                config
        );
        ReflexState result = context.triggerThreatReflex(threatSource, reasonPrefix);
        if (!context.wasThreatTriggerSuppressed()) {
            AiDebugTracer.trace(AiDebugTracer.Category.REFLEX, logger,
                    "Bot %s threat reflex %s (reason=%s, hp=%.2f)",
                    bot.getName(), result.name(), reasonPrefix, healthRatio);
        }
        return result;
    }

    /**
     * Evaluates whether the bot is immersed in water at feet or eye/body level.
     */
    public boolean isWaterImmersed(Location loc) {
        return SwimmingReflexRule.isWaterImmersed(worldAdapter, loc, shouldStayInsideLoadedChunks());
    }

    /**
     * Evaluates whether a 1-block solid obstacle lies ahead with 2-block passable headroom.
     */
    public boolean hasStepJumpObstacleAhead(Location loc) {
        return StepJumpAndUnstuckReflexRule.hasStepJumpObstacleAhead(worldAdapter, loc, shouldStayInsideLoadedChunks());
    }

    /**
     * Evaluates whether lava/fire or a steep drop (>3 blocks without water/solid floor) lies immediately ahead.
     */
    public boolean hasHazardAhead(Location loc, boolean inBotWorld) {
        return HazardAvoidanceReflexRule.hasHazardAhead(worldAdapter, loc, inBotWorld, shouldStayInsideLoadedChunks());
    }

    /**
     * Records a moving tick position and returns {@code true} if horizontal displacement over the
     * 25-tick rolling window is strictly below {@code 0.25} blocks.
     */
    public boolean recordAndCheckUnstuck(UUID botId, Location loc, boolean tryingToMove) {
        if (botId == null || loc == null) {
            return false;
        }
        ReflexContext.ReflexTracker tracker = trackers.computeIfAbsent(botId, ignored -> new ReflexContext.ReflexTracker());
        return StepJumpAndUnstuckReflexRule.recordAndCheckUnstuck(tracker, loc, tryingToMove);
    }

    public void removeBot(UUID botId) {
        if (botId != null) {
            trackers.remove(botId);
        }
    }

    public void clearAll() {
        trackers.clear();
    }

    private boolean shouldStayInsideLoadedChunks() {
        return config == null || config.isStayInsideLoadedChunks();
    }

    private boolean isAirborne(Player bot, UUID botId) {
        if (executor != null && executor.isBotAirborne(botId)) {
            return true;
        }
        org.bukkit.util.Vector vel = (worldAdapter != null && bot != null) ? worldAdapter.getVelocity(bot) : null;
        return vel != null && vel.getY() < -0.15;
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

    private static List<ReflexRule> defaultRules() {
        return List.of(
                new LowHealthRetreatReflexRule(),
                new AmbushedReflexRule(),
                new SwimmingReflexRule(),
                new HazardAvoidanceReflexRule(),
                new StepJumpAndUnstuckReflexRule()
        );
    }

    private static List<ReflexRule> sortRules(List<ReflexRule> input) {
        List<ReflexRule> sorted = new ArrayList<>(input);
        sorted.sort(Comparator.comparingInt(ReflexRule::priority));
        return List.copyOf(sorted);
    }
}
