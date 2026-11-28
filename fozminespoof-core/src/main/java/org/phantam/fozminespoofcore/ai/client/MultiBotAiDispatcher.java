package org.phantam.fozminespoofcore.ai.client;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.DecisionApplier;
import org.phantam.fozminespoofcore.ai.model.DirtyBotNotifier;
import org.phantam.fozminespoofcore.ai.model.ProfileProvider;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.chat.ai.ServerContextTracker;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Fast-loop multi-bot strategic decision dispatcher.
 * Aggregates dirty-flagged bots and periodic refresh candidates into a single batched LLM request
 * while enforcing per-bot decision cooldowns, single in-flight batching, and local heuristic fallback.
 */
public class MultiBotAiDispatcher implements DirtyBotNotifier {

    private static final double ENTITY_SCAN_RADIUS = 16.0;
    private static final double ENTITY_SCAN_VERTICAL = 8.0;

    record DirtyEntry(UUID botId, String reason, long markedAtTick) {}

    private final JavaPlugin plugin;
    private final AiBehaviorConfig config;
    private final AiApiClient aiApiClient;
    private final ProfileProvider profileProvider;
    private final DecisionApplier decisionApplier;
    private final Supplier<Collection<Player>> activeBotsSupplier;
    private final Supplier<String> worldTimePhaseSupplier;
    private final Supplier<String> recentChatSupplier;
    private final Executor mainThreadExecutor;
    private final LongSupplier tickSupplier;
    private final Logger logger;

    private final ConcurrentHashMap<UUID, DirtyEntry> dirtyQueue = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> lastDecisionTickByBot = new ConcurrentHashMap<>();
    private final AtomicBoolean batchInFlight = new AtomicBoolean(false);
    private final AtomicLong internalTickFallback = new AtomicLong(0L);

    private volatile BukkitTask flushTask;

    public MultiBotAiDispatcher(JavaPlugin plugin,
                                AiBehaviorConfig config,
                                AiApiClient aiApiClient,
                                ProfileProvider profileProvider,
                                DecisionApplier decisionApplier,
                                FakePlayerManager fakePlayerManager,
                                ServerContextTracker serverContextTracker,
                                Logger logger) {
        this(
                plugin,
                config,
                aiApiClient,
                profileProvider,
                decisionApplier,
                () -> collectOnlineBotPlayers(fakePlayerManager),
                () -> resolveWorldTimePhase(serverContextTracker),
                () -> resolveRecentChatSnippet(serverContextTracker),
                createBukkitMainExecutor(plugin),
                createBukkitTickSupplier(plugin),
                logger != null ? logger : (plugin != null ? plugin.getLogger() : Logger.getLogger(MultiBotAiDispatcher.class.getName()))
        );
    }

    MultiBotAiDispatcher(AiBehaviorConfig config,
                         AiApiClient aiApiClient,
                         ProfileProvider profileProvider,
                         DecisionApplier decisionApplier,
                         Supplier<Collection<Player>> activeBotsSupplier,
                         Supplier<String> worldTimePhaseSupplier,
                         Supplier<String> recentChatSupplier,
                         Executor mainThreadExecutor,
                         LongSupplier tickSupplier,
                         Logger logger) {
        this(
                null,
                config,
                aiApiClient,
                profileProvider,
                decisionApplier,
                activeBotsSupplier,
                worldTimePhaseSupplier,
                recentChatSupplier,
                mainThreadExecutor,
                tickSupplier,
                logger
        );
    }

    private MultiBotAiDispatcher(JavaPlugin plugin,
                                 AiBehaviorConfig config,
                                 AiApiClient aiApiClient,
                                 ProfileProvider profileProvider,
                                 DecisionApplier decisionApplier,
                                 Supplier<Collection<Player>> activeBotsSupplier,
                                 Supplier<String> worldTimePhaseSupplier,
                                 Supplier<String> recentChatSupplier,
                                 Executor mainThreadExecutor,
                                 LongSupplier tickSupplier,
                                 Logger logger) {
        this.plugin = plugin;
        this.config = Objects.requireNonNull(config, "config");
        this.aiApiClient = aiApiClient;
        this.profileProvider = Objects.requireNonNull(profileProvider, "profileProvider");
        this.decisionApplier = Objects.requireNonNull(decisionApplier, "decisionApplier");
        this.activeBotsSupplier = activeBotsSupplier != null ? activeBotsSupplier : List::of;
        this.worldTimePhaseSupplier = worldTimePhaseSupplier != null ? worldTimePhaseSupplier : () -> "DAY";
        this.recentChatSupplier = recentChatSupplier != null ? recentChatSupplier : () -> "";
        this.mainThreadExecutor = mainThreadExecutor != null ? mainThreadExecutor : Runnable::run;
        this.tickSupplier = tickSupplier != null ? tickSupplier : internalTickFallback::incrementAndGet;
        this.logger = logger != null ? logger : Logger.getLogger(MultiBotAiDispatcher.class.getName());
    }

    /**
     * Starts the main-thread periodic flush task at {@code flushIntervalTicks}.
     */
    public synchronized void start() {
        stop();
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }
        long period = Math.max(10L, config.getDispatcherFlushIntervalTicks());
        this.flushTask = Bukkit.getScheduler().runTaskTimer(plugin, this::flushBatchCycle, period, period);
        DebugLogger.log(logger, "MultiBotAiDispatcher: started (flushIntervalTicks=%d, maxBotsPerBatch=%d)",
                period, config.getMaxBotsPerBatch());
    }

    /**
     * Stops the periodic flush task and clears queued dirty state.
     */
    public synchronized void stop() {
        BukkitTask task = this.flushTask;
        this.flushTask = null;
        if (task != null) {
            task.cancel();
        }
        dirtyQueue.clear();
        lastDecisionTickByBot.clear();
        batchInFlight.set(false);
    }

    @Override
    public void markDirty(Player bot, String reason) {
        if (bot == null) {
            return;
        }
        UUID botId = bot.getUniqueId();
        if (botId == null) {
            return;
        }
        String normalizedReason = (reason != null && !reason.isBlank()) ? reason.trim() : "DIRTY";
        long nowTick = tickSupplier.getAsLong();
        dirtyQueue.compute(botId, (id, existing) ->
                existing == null
                        ? new DirtyEntry(id, normalizedReason, nowTick)
                        : new DirtyEntry(id, normalizedReason, Math.min(existing.markedAtTick(), nowTick))
        );
    }

    /**
     * Removes all tracked dispatcher state for a despawned or removed bot.
     */
    public void removeBot(UUID botId) {
        if (botId == null) {
            return;
        }
        dirtyQueue.remove(botId);
        lastDecisionTickByBot.remove(botId);
    }

    /**
     * Returns the current number of pending dirty bots awaiting dispatch.
     */
    public int getPendingDirtyCount() {
        return dirtyQueue.size();
    }

    /**
     * Triggers an immediate batch dispatch for all active bots (e.g., for {@code /spoof ai dispatch}),
     * bypassing per-bot cooldowns.
     */
    public CompletableFuture<BatchDecisionResponse> dispatchNowAsync() {
        CompletableFuture<BatchDecisionResponse> result = new CompletableFuture<>();
        mainThreadExecutor.execute(() -> {
            try {
                Collection<Player> activeBots = activeBotsSupplier.get();
                if (activeBots == null || activeBots.isEmpty()) {
                    result.complete(new BatchDecisionResponse(List.of()));
                    return;
                }
                for (Player bot : activeBots) {
                    if (bot != null && bot.getUniqueId() != null) {
                        markDirty(bot, "MANUAL_DISPATCH");
                    }
                }
                dispatchBatchInternal(true, result);
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        return result;
    }

    /**
     * Executes one main-thread flush cycle (called periodically by Bukkit scheduler or directly in unit tests).
     */
    CompletableFuture<BatchDecisionResponse> flushBatchCycle() {
        if (!config.isEnabled() || !config.isDispatcherEnabled()) {
            return CompletableFuture.completedFuture(new BatchDecisionResponse(List.of()));
        }
        CompletableFuture<BatchDecisionResponse> result = new CompletableFuture<>();
        dispatchBatchInternal(false, result);
        return result;
    }

    private void dispatchBatchInternal(boolean bypassCooldown, CompletableFuture<BatchDecisionResponse> completionOut) {
        if (!batchInFlight.compareAndSet(false, true)) {
            completionOut.complete(new BatchDecisionResponse(List.of()));
            return;
        }

        try {
            long currentTick = tickSupplier.getAsLong();
            int maxPerBatch = Math.max(1, config.getMaxBotsPerBatch());
            int cooldownTicks = Math.max(0, config.getMinDecisionCooldownTicks());
            int periodicRefreshTicks = Math.max(1, config.getPeriodicRefreshTicks());

            Collection<Player> activeBotsRaw = activeBotsSupplier.get();
            if (activeBotsRaw == null || activeBotsRaw.isEmpty()) {
                batchInFlight.set(false);
                completionOut.complete(new BatchDecisionResponse(List.of()));
                return;
            }

            Map<UUID, Player> activeByUuid = new HashMap<>();
            List<Player> eligibleWorldBots = new ArrayList<>();
            for (Player bot : activeBotsRaw) {
                if (bot == null || bot.getUniqueId() == null) {
                    continue;
                }
                if (isBotInActiveWorld(bot)) {
                    activeByUuid.put(bot.getUniqueId(), bot);
                    eligibleWorldBots.add(bot);
                }
            }

            // Prune dirty entries for bots no longer active
            dirtyQueue.keySet().removeIf(uuid -> !activeByUuid.containsKey(uuid));

            List<SelectedBot> selected = new ArrayList<>(maxPerBatch);

            // 1. Pick eligible dirty bots oldest-first
            List<DirtyEntry> sortedDirty = dirtyQueue.values().stream()
                    .sorted(Comparator.comparingLong(DirtyEntry::markedAtTick))
                    .toList();
            for (DirtyEntry entry : sortedDirty) {
                if (selected.size() >= maxPerBatch) {
                    break;
                }
                Player bot = activeByUuid.get(entry.botId());
                if (bot == null) {
                    continue;
                }
                if (!bypassCooldown && isOnCooldown(entry.botId(), currentTick, cooldownTicks)) {
                    continue;
                }
                if (dirtyQueue.remove(entry.botId(), entry)) {
                    selected.add(new SelectedBot(bot, entry.reason()));
                }
            }

            // 2. Fill remaining batch slots with periodic refresh bots
            if (selected.size() < maxPerBatch) {
                for (Player bot : eligibleWorldBots) {
                    if (selected.size() >= maxPerBatch) {
                        break;
                    }
                    UUID botId = bot.getUniqueId();
                    if (containsBot(selected, botId)) {
                        continue;
                    }
                    Long lastTick = lastDecisionTickByBot.get(botId);
                    boolean refreshDue = (lastTick == null)
                            || (currentTick - lastTick >= periodicRefreshTicks)
                            || decisionApplier.isActionCompleted(botId);
                    if (refreshDue && (bypassCooldown || !isOnCooldown(botId, currentTick, cooldownTicks))) {
                        selected.add(new SelectedBot(bot, "PERIODIC_REFRESH"));
                    }
                }
            }

            if (selected.isEmpty()) {
                batchInFlight.set(false);
                completionOut.complete(new BatchDecisionResponse(List.of()));
                return;
            }

            ServerBehaviorProfile profile = safeProfile();
            String worldTimePhase = safeNonBlank(worldTimePhaseSupplier.get(), "DAY");
            String chatSnippet = safeTrim(recentChatSupplier.get());

            List<BatchDecisionRequest.BotSnapshot> snapshots = new ArrayList<>(selected.size());
            Map<String, Player> lookupByIdOrName = new HashMap<>(selected.size() * 2);
            for (SelectedBot sb : selected) {
                Player bot = sb.bot();
                UUID botId = bot.getUniqueId();
                BatchDecisionRequest.BotSnapshot snap = buildSnapshot(bot, sb.reason(), chatSnippet);
                snapshots.add(snap);
                lookupByIdOrName.put(botId.toString().toLowerCase(Locale.ROOT), bot);
                if (bot.getName() != null && !bot.getName().isBlank()) {
                    lookupByIdOrName.put(bot.getName().toLowerCase(Locale.ROOT), bot);
                }
            }

            BatchDecisionRequest request = new BatchDecisionRequest(profile, currentTick, worldTimePhase, snapshots);

            boolean canCallApi = aiApiClient != null
                    && aiApiClient.isConfigured()
                    && !aiApiClient.isRateLimited();

            if (!canCallApi) {
                BatchDecisionResponse fallback = buildHeuristicFallback(request);
                deliverDecisionsOnMainThread(fallback, lookupByIdOrName, currentTick, completionOut);
                return;
            }

            aiApiClient.requestBatchDecisions(request)
                    .whenComplete((response, ex) -> {
                        if (ex != null) {
                            DebugLogger.log(logger, "MultiBotAiDispatcher: AI batch failed (%s)", ex.getMessage());
                        }
                        BatchDecisionResponse effective = response;
                        if (effective == null || effective.decisions().isEmpty()) {
                            effective = buildHeuristicFallback(request);
                        }
                        deliverDecisionsOnMainThread(effective, lookupByIdOrName, currentTick, completionOut);
                    });
        } catch (Throwable t) {
            batchInFlight.set(false);
            logger.log(Level.WARNING, "[MultiBotAiDispatcher] Batch dispatch error: " + t.getMessage(), t);
            completionOut.completeExceptionally(t);
        }
    }

    private void deliverDecisionsOnMainThread(BatchDecisionResponse response,
                                              Map<String, Player> lookupByIdOrName,
                                              long dispatchedTick,
                                              CompletableFuture<BatchDecisionResponse> completionOut) {
        BatchDecisionResponse safeResponse = (response != null)
                ? response
                : new BatchDecisionResponse(List.of());
        try {
            mainThreadExecutor.execute(() -> {
                try {
                    long applyTick = Math.max(dispatchedTick, tickSupplier.getAsLong());
                    for (BatchDecisionResponse.BotCommand cmd : safeResponse.decisions()) {
                        if (cmd == null || cmd.botId().isBlank()) {
                            continue;
                        }
                        Player target = lookupByIdOrName.get(cmd.botId().toLowerCase(Locale.ROOT));
                        if (target == null) {
                            continue;
                        }
                        lastDecisionTickByBot.put(target.getUniqueId(), applyTick);
                        decisionApplier.applyStrategicDecision(target, cmd);
                    }
                } catch (Throwable t) {
                    logger.log(Level.WARNING, "[MultiBotAiDispatcher] Failed to apply decisions on main thread: "
                            + t.getMessage(), t);
                } finally {
                    batchInFlight.set(false);
                    completionOut.complete(safeResponse);
                }
            });
        } catch (Throwable scheduleFailure) {
            batchInFlight.set(false);
            completionOut.complete(safeResponse);
        }
    }

    /**
     * Generates local heuristic decisions using {@link ServerBehaviorProfile} and {@link ContextVector}
     * when remote AI calls are unconfigured, rate-limited, or fail.
     */
    BatchDecisionResponse buildHeuristicFallback(BatchDecisionRequest request) {
        if (!config.isColdStartFallbackEnabled() || request == null || request.bots().isEmpty()) {
            return new BatchDecisionResponse(List.of());
        }
        ServerBehaviorProfile profile = request.serverProfile();
        List<BatchDecisionResponse.BotCommand> commands = new ArrayList<>(request.bots().size());

        for (BatchDecisionRequest.BotSnapshot bot : request.bots()) {
            commands.add(chooseHeuristicCommand(bot, profile, request.serverTick()));
        }
        return new BatchDecisionResponse(commands);
    }

    private static BatchDecisionResponse.BotCommand chooseHeuristicCommand(BatchDecisionRequest.BotSnapshot bot,
                                                                           ServerBehaviorProfile profile,
                                                                           long serverTick) {
        ContextVector ctx = bot.context() != null
                ? bot.context()
                : new ContextVector(1.0, 1.0, 1.0, 0.0, 0.0, 0.0);

        if (bot.activeReflex() == ReflexState.AMBUSHED
                || bot.activeReflex() == ReflexState.LOW_HEALTH_RETREAT
                || ctx.getHealthRatio() <= profile.getRetreatHealthThreshold()) {
            return new BatchDecisionResponse.BotCommand(
                    bot.botId(), StrategicState.FLEE,
                    null, null, null,
                    !bot.nearestEntityName().isBlank() ? bot.nearestEntityName() : null,
                    null, 60, 0.9, "heuristic:retreat"
            );
        }

        int approxFood = (int) Math.round(ctx.getFoodRatio() * 20.0);
        if (approxFood <= profile.getEatFoodThreshold()
                && (ctx.getHeldItemCategory() >= 0.9 || approxFood <= Math.max(6, profile.getEatFoodThreshold() - 4))) {
            return new BatchDecisionResponse.BotCommand(
                    bot.botId(), StrategicState.EAT,
                    null, null, null, null, null,
                    40, 0.8, "heuristic:eat"
            );
        }

        if (ctx.getNearestEntityType() >= 0.45
                && ctx.getNearestEntityDist() <= 0.40
                && Math.abs(ctx.getHeldItemCategory() - ContextVector.HeldItemCategory.WEAPON.getValue()) < 0.15) {
            return new BatchDecisionResponse.BotCommand(
                    bot.botId(), StrategicState.ATTACK,
                    null, null, null,
                    !bot.nearestEntityName().isBlank() ? bot.nearestEntityName() : null,
                    null, 60, 0.75, "heuristic:engage"
            );
        }

        if (ctx.getFrontBlocked() >= 0.5) {
            return new BatchDecisionResponse.BotCommand(
                    bot.botId(), StrategicState.LOOK_AROUND,
                    null, null, null, null, null,
                    30, 0.4, "heuristic:front_blocked"
            );
        }

        int selector = Math.abs((bot.botId() + ":" + serverTick).hashCode()) % 100;
        double lookThreshold = profile.getIdleLookFrequency() * 100.0;
        StrategicState idleOrWander = (selector < lookThreshold) ? StrategicState.LOOK_AROUND : StrategicState.WANDER;
        return new BatchDecisionResponse.BotCommand(
                bot.botId(), idleOrWander,
                null, null, null, null, null,
                80, 0.3, "heuristic:cold_start_roam"
        );
    }

    private BatchDecisionRequest.BotSnapshot buildSnapshot(Player bot, String reason, String chatSnippet) {
        UUID botId = bot.getUniqueId();
        StrategicState currentState = decisionApplier.getCurrentStrategicState(botId);
        ReflexState activeReflex = decisionApplier.getCurrentReflexState(botId);

        double healthRatio = computeHealthRatio(bot);
        double foodRatio = clampUnit(bot.getFoodLevel() / 20.0);
        ContextVector.HeldItemCategory heldCategory = classifyHeldItem(bot);

        Location loc = safeLocation(bot);
        World world = safeWorld(bot, loc);
        String worldName = (world != null && world.getName() != null) ? world.getName() : "world";
        double x = loc != null ? loc.getX() : 0.0;
        double y = loc != null ? loc.getY() : 64.0;
        double z = loc != null ? loc.getZ() : 0.0;
        String biomeName = resolveBiomeName(world, loc);
        boolean frontBlocked = isFrontBlocked(loc);

        NearestEntityInfo nearest = findNearestEntity(bot, loc);

        ContextVector context = new ContextVector(
                healthRatio,
                foodRatio,
                nearest.normalizedDist(),
                nearest.entityTypeWeight(),
                frontBlocked,
                heldCategory
        );

        return new BatchDecisionRequest.BotSnapshot(
                botId.toString(),
                currentState,
                activeReflex,
                reason,
                context,
                worldName,
                x, y, z,
                biomeName,
                nearest.entityName(),
                chatSnippet
        );
    }

    private record NearestEntityInfo(double normalizedDist, double entityTypeWeight, String entityName) {}

    private static NearestEntityInfo findNearestEntity(Player bot, Location botLoc) {
        if (botLoc == null) {
            return new NearestEntityInfo(1.0, 0.0, "");
        }
        try {
            List<Entity> nearby = bot.getNearbyEntities(ENTITY_SCAN_RADIUS, ENTITY_SCAN_VERTICAL, ENTITY_SCAN_RADIUS);
            if (nearby == null || nearby.isEmpty()) {
                return new NearestEntityInfo(1.0, 0.0, "");
            }
            Entity closest = null;
            double closestDistSq = Double.MAX_VALUE;
            for (Entity entity : nearby) {
                if (entity == null || entity.equals(bot) || !(entity instanceof LivingEntity)) {
                    continue;
                }
                Location entityLoc = entity.getLocation();
                if (entityLoc == null || (entityLoc.getWorld() != null && !entityLoc.getWorld().equals(botLoc.getWorld()))) {
                    continue;
                }
                double dSq = botLoc.distanceSquared(entityLoc);
                if (dSq < closestDistSq) {
                    closestDistSq = dSq;
                    closest = entity;
                }
            }
            if (closest == null) {
                return new NearestEntityInfo(1.0, 0.0, "");
            }
            double dist = Math.sqrt(closestDistSq);
            double normalizedDist = clampUnit(dist / ENTITY_SCAN_RADIUS);
            double typeWeight = (closest instanceof Player) ? 1.0 : 0.5;
            String name = closest.getName() != null ? closest.getName() : closest.getType().name();
            return new NearestEntityInfo(normalizedDist, typeWeight, name);
        } catch (Throwable ignored) {
            return new NearestEntityInfo(1.0, 0.0, "");
        }
    }

    private static double computeHealthRatio(Player bot) {
        try {
            AttributeInstance maxAttr = bot.getAttribute(Attribute.GENERIC_MAX_HEALTH);
            double maxHealth = (maxAttr != null && maxAttr.getValue() > 0.0) ? maxAttr.getValue() : 20.0;
            return clampUnit(bot.getHealth() / maxHealth);
        } catch (Throwable ignored) {
            return 1.0;
        }
    }

    private static ContextVector.HeldItemCategory classifyHeldItem(Player bot) {
        try {
            EntityEquipment equipment = bot.getEquipment();
            ItemStack mainHand = equipment != null ? equipment.getItemInMainHand() : null;
            if (mainHand == null || mainHand.getType() == Material.AIR) {
                return ContextVector.HeldItemCategory.EMPTY;
            }
            Material type = mainHand.getType();
            if (type.isEdible()) {
                return ContextVector.HeldItemCategory.FOOD;
            }
            String name = type.name();
            if (name.endsWith("_SWORD") || name.endsWith("_AXE")
                    || type == Material.BOW || type == Material.CROSSBOW || type == Material.TRIDENT) {
                return ContextVector.HeldItemCategory.WEAPON;
            }
            if (name.endsWith("_PICKAXE") || name.endsWith("_SHOVEL") || name.endsWith("_HOE")
                    || type == Material.SHEARS || type == Material.FISHING_ROD) {
                return ContextVector.HeldItemCategory.TOOL;
            }
            return ContextVector.HeldItemCategory.EMPTY;
        } catch (Throwable ignored) {
            return ContextVector.HeldItemCategory.EMPTY;
        }
    }

    private static Location safeLocation(Player bot) {
        try {
            return bot.getLocation();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static World safeWorld(Player bot, Location loc) {
        if (loc != null) {
            try {
                World w = loc.getWorld();
                if (w != null) {
                    return w;
                }
            } catch (Throwable ignored) {
                // World may have been unloaded (WeakReference cleared)
            }
        }
        try {
            return bot.getWorld();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String resolveBiomeName(World world, Location loc) {
        if (world == null || loc == null) {
            return "PLAINS";
        }
        try {
            var biome = world.getBiome(loc);
            return biome != null ? biome.name() : "PLAINS";
        } catch (Throwable ignored) {
            return "PLAINS";
        }
    }

    private static boolean isFrontBlocked(Location loc) {
        if (loc == null) {
            return false;
        }
        try {
            if (loc.getWorld() == null) {
                return false;
            }
            Vector dir = loc.getDirection();
            if (dir == null) {
                return false;
            }
            Vector horizontal = dir.clone().setY(0);
            if (horizontal.lengthSquared() < 1e-6) {
                return false;
            }
            horizontal.normalize();
            Location ahead = loc.clone().add(horizontal);
            Block feetBlock = ahead.getBlock();
            Block headBlock = ahead.clone().add(0, 1, 0).getBlock();
            return (feetBlock != null && feetBlock.getType().isSolid())
                    || (headBlock != null && headBlock.getType().isSolid());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isBotInActiveWorld(Player bot) {
        List<String> activeWorlds = config.getActiveWorlds();
        if (activeWorlds == null || activeWorlds.isEmpty()) {
            return true;
        }
        Location loc = safeLocation(bot);
        World world = safeWorld(bot, loc);
        if (world == null || world.getName() == null) {
            return false;
        }
        String worldName = world.getName();
        for (String allowed : activeWorlds) {
            if (allowed != null && allowed.equalsIgnoreCase(worldName)) {
                return true;
            }
        }
        return false;
    }

    private boolean isOnCooldown(UUID botId, long currentTick, int cooldownTicks) {
        if (cooldownTicks <= 0) {
            return false;
        }
        Long lastTick = lastDecisionTickByBot.get(botId);
        return lastTick != null && (currentTick - lastTick) < cooldownTicks;
    }

    private ServerBehaviorProfile safeProfile() {
        ServerBehaviorProfile profile = profileProvider.getCurrentProfile();
        return profile != null ? profile.validated() : ServerBehaviorProfile.coldStartDefault();
    }

    private static boolean containsBot(List<SelectedBot> selected, UUID botId) {
        for (SelectedBot sb : selected) {
            if (botId.equals(sb.bot().getUniqueId())) {
                return true;
            }
        }
        return false;
    }

    private record SelectedBot(Player bot, String reason) {}

    private static Collection<Player> collectOnlineBotPlayers(FakePlayerManager fakePlayerManager) {
        if (fakePlayerManager == null) {
            return List.of();
        }
        Collection<FakePlayerData> onlineData = fakePlayerManager.getOnlineBotsData();
        if (onlineData == null || onlineData.isEmpty()) {
            return List.of();
        }
        List<Player> players = new ArrayList<>(onlineData.size());
        for (FakePlayerData data : onlineData) {
            if (data == null || data.getName() == null) {
                continue;
            }
            Player entity = fakePlayerManager.getOnlineBotEntity(data.getName());
            if (entity != null && entity.isOnline()) {
                players.add(entity);
            }
        }
        return players;
    }

    private static String resolveWorldTimePhase(ServerContextTracker tracker) {
        if (tracker == null) {
            return "DAY";
        }
        String label = tracker.getSnapshot().timeOfDayLabel();
        return (label != null && !label.isBlank()) ? label.trim().toUpperCase(Locale.ROOT) : "DAY";
    }

    private static String resolveRecentChatSnippet(ServerContextTracker tracker) {
        if (tracker == null) {
            return "";
        }
        List<ServerContextTracker.ChatEntry> chats = tracker.getSnapshot().recentChat();
        if (chats == null || chats.isEmpty()) {
            return "";
        }
        int start = Math.max(0, chats.size() - 3);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < chats.size(); i++) {
            ServerContextTracker.ChatEntry entry = chats.get(i);
            if (entry == null || entry.message() == null || entry.message().isBlank()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(" | ");
            }
            sb.append(entry.sender()).append(": ").append(entry.message());
        }
        return sb.toString();
    }

    private static Executor createBukkitMainExecutor(JavaPlugin plugin) {
        if (plugin == null) {
            return Runnable::run;
        }
        return runnable -> {
            if (Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
                runnable.run();
            } else if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, runnable);
            } else {
                throw new java.util.concurrent.RejectedExecutionException("Plugin is disabled");
            }
        };
    }

    private static LongSupplier createBukkitTickSupplier(JavaPlugin plugin) {
        return () -> {
            if (plugin != null && Bukkit.getServer() != null) {
                return Bukkit.getCurrentTick();
            }
            return System.currentTimeMillis() / 50L;
        };
    }

    private static double clampUnit(double val) {
        if (!Double.isFinite(val)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, val));
    }

    private static String safeNonBlank(String val, String fallback) {
        return (val != null && !val.isBlank()) ? val.trim() : fallback;
    }

    private static String safeTrim(String val) {
        return val != null ? val.trim() : "";
    }

    boolean isBatchInFlight() {
        return batchInFlight.get();
    }
}
