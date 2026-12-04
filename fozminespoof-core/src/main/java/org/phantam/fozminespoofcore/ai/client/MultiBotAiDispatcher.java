package org.phantam.fozminespoofcore.ai.client;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.DecisionApplier;
import org.phantam.fozminespoofcore.ai.model.DirtyBotNotifier;
import org.phantam.fozminespoofcore.ai.model.ProfileProvider;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.perception.BotPerceptionService;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;
import org.phantam.fozminespoofcore.ai.plan.GoalType;
import org.phantam.fozminespoofcore.chat.ai.ServerContextTracker;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiPredicate;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Fast-loop multi-bot strategic decision dispatcher.
 * Aggregates dirty-flagged bots and periodic refresh candidates into a single batched LLM request
 * while enforcing per-bot decision cooldowns, persona enrichment, self-talk suppression,
 * global/per-bot chat rate gates, chat-engine delegation hooks, and weight-aware local fallback.
 */
public class MultiBotAiDispatcher implements DirtyBotNotifier {

    private static final double ENTITY_SCAN_RADIUS = 16.0;
    private static final double ENTITY_SCAN_VERTICAL = 8.0;
    private static final long SKIP_LOG_THROTTLE_TICKS = 300L;

    /**
     * Decoupled persona descriptor supplied for each bot snapshot without coupling {@code ai.client}
     * directly to {@code chat.ai}.
     */
    public record BotPersonaInfo(
            String personality,
            String speakingStyle,
            Map<String, Double> traitWeights
    ) {
        public BotPersonaInfo {
            personality = (personality != null) ? personality.trim() : "";
            speakingStyle = (speakingStyle != null) ? speakingStyle.trim() : "";
            if (traitWeights == null || traitWeights.isEmpty()) {
                traitWeights = Map.of();
            } else {
                Map<String, Double> sanitized = new HashMap<>();
                for (Map.Entry<String, Double> entry : traitWeights.entrySet()) {
                    if (entry.getKey() != null && !entry.getKey().isBlank()
                            && entry.getValue() != null
                            && Double.isFinite(entry.getValue())
                            && entry.getValue() >= 0.0) {
                        sanitized.put(entry.getKey().trim().toLowerCase(Locale.ROOT), entry.getValue());
                    }
                }
                traitWeights = Map.copyOf(sanitized);
            }
        }

        public BotPersonaInfo(String personality, String speakingStyle) {
            this(personality, speakingStyle, Map.of());
        }
    }

    /**
     * Functional hook allowing behavior-triggered chat lines to be routed through the chat engine.
     */
    @FunctionalInterface
    public interface BehaviorChatDispatcher {
        boolean dispatch(Player bot, String message);
    }

    record DirtyEntry(UUID botId, String reason, long markedAtTick) {}

    private final JavaPlugin plugin;
    private final AiBehaviorConfig config;
    private final AiApiClient aiApiClient;
    private final ProfileProvider profileProvider;
    private final DecisionApplier decisionApplier;
    private volatile Supplier<Collection<Player>> activeBotsSupplier;
    private final Supplier<String> worldTimePhaseSupplier;
    private final Supplier<String> recentChatSupplier;
    private final Executor mainThreadExecutor;
    private final LongSupplier tickSupplier;
    private final LongSupplier chatClockMillis;
    private final DoubleSupplier chatRollSupplier;
    private final Logger logger;

    private volatile Function<Player, BotPersonaInfo> personaProvider;
    private volatile BiPredicate<Player, String> chatInterceptor;
    private volatile BotPlanController planController;
    private volatile Predicate<UUID> botEligibilityPredicate = uuid -> true;

    private final ConcurrentHashMap<UUID, DirtyEntry> dirtyQueue = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> lastDecisionTickByBot = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> lastUrgentInterruptTickByBot = new ConcurrentHashMap<>();
    private final SkipLogThrottle inFlightSkipThrottle = new SkipLogThrottle();
    private final SkipLogThrottle busyPlanSkipThrottle = new SkipLogThrottle();
    private final SkipLogThrottle batchCycleSkipThrottle = new SkipLogThrottle();
    private final Object chatGateLock = new Object();
    private final Map<UUID, Long> lastChatMsByBot = new HashMap<>();
    private long lastGlobalChatMs = Long.MIN_VALUE;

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
                fakePlayerManager,
                serverContextTracker,
                null,
                null,
                logger
        );
    }

    public MultiBotAiDispatcher(JavaPlugin plugin,
                                AiBehaviorConfig config,
                                AiApiClient aiApiClient,
                                ProfileProvider profileProvider,
                                DecisionApplier decisionApplier,
                                FakePlayerManager fakePlayerManager,
                                ServerContextTracker serverContextTracker,
                                Function<Player, BotPersonaInfo> personaProvider,
                                BiPredicate<Player, String> chatInterceptor,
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
                System::currentTimeMillis,
                () -> ThreadLocalRandom.current().nextDouble(),
                personaProvider,
                chatInterceptor,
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
                System::currentTimeMillis,
                () -> ThreadLocalRandom.current().nextDouble(),
                null,
                null,
                logger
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
                         LongSupplier chatClockMillis,
                         DoubleSupplier chatRollSupplier,
                         Function<Player, BotPersonaInfo> personaProvider,
                         BiPredicate<Player, String> chatInterceptor,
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
                chatClockMillis,
                chatRollSupplier,
                personaProvider,
                chatInterceptor,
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
                                 LongSupplier chatClockMillis,
                                 DoubleSupplier chatRollSupplier,
                                 Function<Player, BotPersonaInfo> personaProvider,
                                 BiPredicate<Player, String> chatInterceptor,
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
        this.chatClockMillis = chatClockMillis != null ? chatClockMillis : System::currentTimeMillis;
        this.chatRollSupplier = chatRollSupplier != null ? chatRollSupplier : () -> ThreadLocalRandom.current().nextDouble();
        this.personaProvider = personaProvider;
        this.chatInterceptor = chatInterceptor;
        this.logger = logger != null ? logger : Logger.getLogger(MultiBotAiDispatcher.class.getName());
    }

    public void setActiveBotsSupplier(Supplier<Collection<Player>> activeBotsSupplier) {
        this.activeBotsSupplier = activeBotsSupplier != null ? activeBotsSupplier : List::of;
    }

    public void setPersonaProvider(Function<Player, BotPersonaInfo> personaProvider) {
        this.personaProvider = personaProvider;
    }

    public void setChatInterceptor(BiPredicate<Player, String> chatInterceptor) {
        this.chatInterceptor = chatInterceptor;
    }

    public void setBehaviorChatDispatcher(BehaviorChatDispatcher dispatcher) {
        this.chatInterceptor = (dispatcher != null) ? dispatcher::dispatch : null;
    }

    public void setPlanController(BotPlanController planController) {
        this.planController = planController;
    }

    public BotPlanController getPlanController() {
        return planController;
    }

    public void setBotEligibilityPredicate(Predicate<UUID> botEligibilityPredicate) {
        this.botEligibilityPredicate = (botEligibilityPredicate != null) ? botEligibilityPredicate : uuid -> true;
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
        AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                "Dispatcher started (flushIntervalTicks=%d, maxBotsPerBatch=%d, cooldownTicks=%d)",
                period, config.getMaxBotsPerBatch(), config.getMinDecisionCooldownTicks());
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
        lastUrgentInterruptTickByBot.clear();
        inFlightSkipThrottle.reset();
        busyPlanSkipThrottle.reset();
        batchCycleSkipThrottle.reset();
        synchronized (chatGateLock) {
            lastChatMsByBot.clear();
            lastGlobalChatMs = Long.MIN_VALUE;
        }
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
        if (isUrgentInterruptReason(normalizedReason)) {
            lastUrgentInterruptTickByBot.merge(botId, nowTick, Math::max);
        }
        dirtyQueue.compute(botId, (id, existing) -> {
            if (existing == null) {
                return new DirtyEntry(id, normalizedReason, nowTick);
            }
            String effectiveReason = (isUrgentInterruptReason(existing.reason())
                    && !isUrgentInterruptReason(normalizedReason))
                    ? existing.reason()
                    : normalizedReason;
            return new DirtyEntry(id, effectiveReason, Math.min(existing.markedAtTick(), nowTick));
        });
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
        lastUrgentInterruptTickByBot.remove(botId);
        synchronized (chatGateLock) {
            lastChatMsByBot.remove(botId);
        }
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
            long nowTick = tickSupplier.getAsLong();
            inFlightSkipThrottle.logOrSuppress(
                    AiDebugTracer.Category.BEHAVIOR,
                    logger,
                    nowTick,
                    "IN_FLIGHT",
                    "Skipped batch flush because another batch is already in flight"
            );
            completionOut.complete(new BatchDecisionResponse(List.of()));
            return;
        }

        try {
            long currentTick = tickSupplier.getAsLong();
            inFlightSkipThrottle.flushCleared(
                    AiDebugTracer.Category.BEHAVIOR, logger, currentTick, "In-flight batch skip");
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
                if (isBotAliveAndEligible(bot) && isBotInActiveWorld(bot)) {
                    activeByUuid.put(bot.getUniqueId(), bot);
                    eligibleWorldBots.add(bot);
                }
            }

            // Prune dirty entries for bots no longer active
            dirtyQueue.keySet().removeIf(uuid -> !activeByUuid.containsKey(uuid));

            List<SelectedBot> selected = new ArrayList<>(maxPerBatch);
            int dirtySelectedCount = 0;
            int cooldownSkippedCount = 0;
            BotPlanController controller = this.planController;
            Set<UUID> busyPlanSkippedBots = new HashSet<>();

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
                if (controller != null && controller.hasPendingWork(entry.botId())
                        && !isUrgentInterruptReason(entry.reason())) {
                    if (dirtyQueue.remove(entry.botId(), entry)) {
                        busyPlanSkippedBots.add(entry.botId());
                    }
                    continue;
                }
                if (!bypassCooldown && isOnCooldown(entry.botId(), currentTick, cooldownTicks)) {
                    cooldownSkippedCount++;
                    continue;
                }
                if (dirtyQueue.remove(entry.botId(), entry)) {
                    selected.add(new SelectedBot(bot, entry.reason()));
                    dirtySelectedCount++;
                }
            }

            // 2. Fill remaining batch slots with periodic refresh bots
            int refreshSelectedCount = 0;
            if (selected.size() < maxPerBatch) {
                for (Player bot : eligibleWorldBots) {
                    if (selected.size() >= maxPerBatch) {
                        break;
                    }
                    UUID botId = bot.getUniqueId();
                    if (containsBot(selected, botId)) {
                        continue;
                    }
                    if (controller != null && controller.hasPendingWork(botId)) {
                        busyPlanSkippedBots.add(botId);
                        continue;
                    }
                    Long lastTick = lastDecisionTickByBot.get(botId);
                    boolean refreshDue = (lastTick == null)
                            || (currentTick - lastTick >= periodicRefreshTicks)
                            || decisionApplier.isActionCompleted(botId);
                    if (refreshDue) {
                        if (bypassCooldown || !isOnCooldown(botId, currentTick, cooldownTicks)) {
                            selected.add(new SelectedBot(bot, "PERIODIC_REFRESH"));
                            refreshSelectedCount++;
                        } else {
                            cooldownSkippedCount++;
                        }
                    }
                }
            }

            int busyPlanSkippedCount = busyPlanSkippedBots.size();
            if (busyPlanSkippedCount > 0) {
                busyPlanSkipThrottle.logOrSuppress(
                        AiDebugTracer.Category.PLAN,
                        logger,
                        currentTick,
                        "busy=" + busyPlanSkippedCount,
                        String.format(Locale.ROOT,
                                "Skipped %d busy-plan bot(s) with pending sequence/goal (tick=%d)",
                                busyPlanSkippedCount, currentTick)
                );
            } else {
                busyPlanSkipThrottle.flushCleared(
                        AiDebugTracer.Category.PLAN, logger, currentTick, "Busy-plan skip");
            }

            if (selected.isEmpty()) {
                if (cooldownSkippedCount > 0 || busyPlanSkippedCount > 0) {
                    batchCycleSkipThrottle.logOrSuppress(
                            AiDebugTracer.Category.BEHAVIOR,
                            logger,
                            currentTick,
                            "cd=" + cooldownSkippedCount + ",busy=" + busyPlanSkippedCount,
                            String.format(Locale.ROOT,
                                    "Batch cycle skipped (cooldownSkipped=%d, busyPlanSkipped=%d, tick=%d)",
                                    cooldownSkippedCount, busyPlanSkippedCount, currentTick)
                    );
                } else {
                    batchCycleSkipThrottle.flushCleared(
                            AiDebugTracer.Category.BEHAVIOR, logger, currentTick, "Batch cycle skip");
                }
                batchInFlight.set(false);
                completionOut.complete(new BatchDecisionResponse(List.of()));
                return;
            }
            batchCycleSkipThrottle.flushCleared(
                    AiDebugTracer.Category.BEHAVIOR, logger, currentTick, "Batch cycle skip");

            ServerBehaviorProfile profile = safeProfile();
            String worldTimePhase = safeNonBlank(worldTimePhaseSupplier.get(), "DAY");
            String chatSnippet = safeTrim(recentChatSupplier.get());

            List<BatchDecisionRequest.BotSnapshot> snapshots = new ArrayList<>(selected.size());
            Map<String, Player> lookupByIdOrName = new HashMap<>(selected.size() * 3);
            Map<UUID, BotPersonaInfo> personaByBotId = new HashMap<>(selected.size());
            for (SelectedBot sb : selected) {
                Player bot = sb.bot();
                UUID botId = bot.getUniqueId();
                BotPersonaInfo persona = resolvePersona(bot);
                if (persona != null) {
                    personaByBotId.put(botId, persona);
                }
                BatchDecisionRequest.BotSnapshot snap = buildSnapshot(bot, sb.reason(), chatSnippet, persona);
                snapshots.add(snap);
                lookupByIdOrName.put(botId.toString().toLowerCase(Locale.ROOT), bot);
                if (bot.getName() != null && !bot.getName().isBlank()) {
                    lookupByIdOrName.put(bot.getName().trim().toLowerCase(Locale.ROOT), bot);
                }
            }
            for (int i = 0; i < selected.size(); i++) {
                lookupByIdOrName.putIfAbsent("b" + (i + 1), selected.get(i).bot());
            }

            BatchDecisionRequest request = new BatchDecisionRequest(profile, currentTick, worldTimePhase, snapshots);
            AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                    "Composed batch (bots=%d, dirty=%d, refresh=%d, cooldownSkipped=%d, busyPlanSkipped=%d, phase=%s, bypass=%s)",
                    snapshots.size(), dirtySelectedCount, refreshSelectedCount, cooldownSkippedCount,
                    busyPlanSkippedCount, worldTimePhase, bypassCooldown);

            boolean canCallApi = aiApiClient != null
                    && aiApiClient.isConfigured()
                    && !aiApiClient.isRateLimited();

            if (!canCallApi) {
                String skipReason = (aiApiClient == null) ? "no_client"
                        : (!aiApiClient.isConfigured() ? "unconfigured" : "rate_limited");
                AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                        "Using local heuristic fallback for %d bot(s) (reason=%s)",
                        snapshots.size(), skipReason);
                BatchDecisionResponse fallback = buildHeuristicFallback(request, personaByBotId, activeByUuid);
                deliverDecisionsOnMainThread(fallback, lookupByIdOrName, chatSnippet, currentTick, completionOut);
                return;
            }

            aiApiClient.requestBatchDecisions(request)
                    .whenComplete((response, ex) -> {
                        if (ex != null) {
                            AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                                    "AI batch request failed (%s) -> heuristic fallback", ex.getMessage());
                        }
                        BatchDecisionResponse effective = response;
                        if (effective == null || effective.decisions().isEmpty()) {
                            AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                                    "AI batch returned empty/null -> heuristic fallback for %d bot(s)",
                                    snapshots.size());
                            effective = buildHeuristicFallback(request, personaByBotId, activeByUuid);
                        }
                        deliverDecisionsOnMainThread(effective, lookupByIdOrName, chatSnippet, currentTick, completionOut);
                    });
        } catch (Throwable t) {
            batchInFlight.set(false);
            logger.log(Level.WARNING, "[MultiBotAiDispatcher] Batch dispatch error: " + t.getMessage(), t);
            completionOut.completeExceptionally(t);
        }
    }

    private void deliverDecisionsOnMainThread(BatchDecisionResponse response,
                                              Map<String, Player> lookupByIdOrName,
                                              String chatSnippet,
                                              long dispatchedTick,
                                              CompletableFuture<BatchDecisionResponse> completionOut) {
        BatchDecisionResponse safeResponse = (response != null)
                ? response
                : new BatchDecisionResponse(List.of());
        try {
            mainThreadExecutor.execute(() -> {
                List<BatchDecisionResponse.BotCommand> appliedCommands = new ArrayList<>(safeResponse.decisions().size());
                try {
                    long applyTick = Math.max(dispatchedTick, tickSupplier.getAsLong());
                    for (BatchDecisionResponse.BotCommand cmd : safeResponse.decisions()) {
                        if (cmd == null || cmd.botId().isBlank()) {
                            continue;
                        }
                        Player target = lookupByIdOrName.get(cmd.botId().trim().toLowerCase(Locale.ROOT));
                        if (target == null) {
                            AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                                    "Ignored decision for unmatched botId=%s",
                                    AiDebugTracer.truncate(cmd.botId(), 36));
                            continue;
                        }
                        if (!isBotAliveAndEligible(target)) {
                            AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                                    "Skipped decision delivery for dead/ineligible bot=%s",
                                    safeBotName(target));
                            continue;
                        }
                        UUID targetId = target.getUniqueId();
                        long lastUrgentTick = lastUrgentInterruptTickByBot.getOrDefault(targetId, Long.MIN_VALUE);
                        if (lastUrgentTick > dispatchedTick && isExecutingDefensiveOrCombatState(targetId)) {
                            AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                                    "Skipped stale decision for %s (dispatchedTick=%d < urgentInterruptTick=%d, state=%s, reflex=%s)",
                                    safeBotName(target), dispatchedTick, lastUrgentTick,
                                    safeStrategicState(targetId), safeReflexState(targetId));
                            continue;
                        }
                        BatchDecisionResponse.BotCommand effectiveCmd = applyChatGuardsAndDelegation(
                                target, cmd, chatSnippet);
                        lastDecisionTickByBot.put(targetId, applyTick);
                        decisionApplier.applyStrategicDecision(target, effectiveCmd);
                        appliedCommands.add(effectiveCmd);
                        AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                                "Applied decision for %s: state=%s duration=%d hasChat=%s reason=%s",
                                safeBotName(target),
                                effectiveCmd.state().name(),
                                effectiveCmd.durationTicks(),
                                effectiveCmd.chatMessage() != null,
                                AiDebugTracer.truncate(effectiveCmd.reason(), 40));
                    }
                } catch (Throwable t) {
                    logger.log(Level.WARNING, "[MultiBotAiDispatcher] Failed to apply decisions on main thread: "
                            + t.getMessage(), t);
                } finally {
                    batchInFlight.set(false);
                    if (inFlightSkipThrottle.hasSuppressed()) {
                        long clearTick = Math.max(dispatchedTick, tickSupplier.getAsLong());
                        inFlightSkipThrottle.flushCleared(
                                AiDebugTracer.Category.BEHAVIOR, logger, clearTick, "In-flight batch skip");
                    }
                    completionOut.complete(new BatchDecisionResponse(appliedCommands));
                }
            });
        } catch (Throwable scheduleFailure) {
            batchInFlight.set(false);
            completionOut.complete(safeResponse);
        }
    }

    private BatchDecisionResponse.BotCommand applyChatGuardsAndDelegation(Player bot,
                                                                           BatchDecisionResponse.BotCommand cmd,
                                                                           String recentChatSnippet) {
        String rawChat = cmd.chatMessage();
        boolean hasChatText = rawChat != null && !rawChat.isBlank();
        if (!hasChatText && cmd.state() != StrategicState.CHAT) {
            return cmd;
        }
        if (!hasChatText) {
            return stripChat(cmd, null);
        }

        String botName = safeBotName(bot);
        if (!config.isAllowBehaviorChat()) {
            AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                    "Dropped behavior chat for %s (reason=allow_behavior_chat_false)", botName);
            return stripChat(cmd, "chat_disabled");
        }

        if (isSelfTalk(botName, rawChat, recentChatSnippet)) {
            AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                    "Suppressed self-talk chat for %s (msg=%s)",
                    botName, AiDebugTracer.truncate(rawChat, 48));
            return stripChat(cmd, "self_talk_suppressed");
        }

        UUID botId = bot.getUniqueId();
        long nowMs = chatClockMillis.getAsLong();
        long globalGapMs = Math.max(0L, config.getMinGlobalChatGapSeconds() * 1000L);
        long perBotGapMs = Math.max(0L, config.getPerBotChatCooldownSeconds() * 1000L);
        double chatChance = config.getBehaviorChatChance();

        synchronized (chatGateLock) {
            if (globalGapMs > 0L && lastGlobalChatMs != Long.MIN_VALUE && (nowMs - lastGlobalChatMs) < globalGapMs) {
                long remainingSec = Math.max(1L, (globalGapMs - (nowMs - lastGlobalChatMs) + 999L) / 1000L);
                AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                        "Dropped behavior chat for %s (reason=global_cooldown, remaining=%ds)",
                        botName, remainingSec);
                return stripChat(cmd, "global_cooldown");
            }

            Long lastBotMs = lastChatMsByBot.get(botId);
            if (perBotGapMs > 0L && lastBotMs != null && (nowMs - lastBotMs) < perBotGapMs) {
                long remainingSec = Math.max(1L, (perBotGapMs - (nowMs - lastBotMs) + 999L) / 1000L);
                AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                        "Dropped behavior chat for %s (reason=per_bot_cooldown, remaining=%ds)",
                        botName, remainingSec);
                return stripChat(cmd, "per_bot_cooldown");
            }

            if (chatChance <= 0.0 || (chatChance < 1.0 && chatRollSupplier.getAsDouble() >= chatChance)) {
                AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                        "Dropped behavior chat for %s (reason=chat_chance, chance=%.2f)",
                        botName, chatChance);
                return stripChat(cmd, "chat_chance");
            }

            lastGlobalChatMs = nowMs;
            lastChatMsByBot.put(botId, nowMs);
        }

        BiPredicate<Player, String> interceptor = this.chatInterceptor;
        if (config.isDelegateToChatEngine() && interceptor != null) {
            boolean delegated = false;
            try {
                delegated = interceptor.test(bot, rawChat.trim());
            } catch (Throwable t) {
                logger.log(Level.WARNING, "[MultiBotAiDispatcher] Chat interceptor failed for "
                        + botName + ": " + t.getMessage(), t);
            }
            AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                    "Delegated behavior chat for %s to chat engine (accepted=%s)", botName, delegated);
            return stripChat(cmd, delegated ? "delegated_to_chat_engine" : "chat_interceptor_declined");
        }

        return cmd;
    }

    private static BatchDecisionResponse.BotCommand stripChat(BatchDecisionResponse.BotCommand cmd, String tag) {
        StrategicState nextState = cmd.state();
        if (nextState == StrategicState.CHAT) {
            nextState = (cmd.targetEntity() != null) ? StrategicState.SOCIALIZE : StrategicState.IDLE;
        }
        String nextReason = cmd.reason();
        if (tag != null && !tag.isBlank()) {
            nextReason = nextReason.isBlank() ? tag : nextReason + ":" + tag;
        }
        return new BatchDecisionResponse.BotCommand(
                cmd.botId(),
                nextState,
                cmd.targetX(),
                cmd.targetY(),
                cmd.targetZ(),
                cmd.targetEntity(),
                null,
                cmd.durationTicks(),
                cmd.urgency(),
                nextReason,
                cmd.sequence(),
                cmd.goalType(),
                cmd.blueprintId(),
                cmd.targetCount()
        );
    }

    /**
     * Detects self-talk: either the latest message in {@code recentChatSnippet} was sent by {@code botName}
     * itself, or {@code chatMessage} directly addresses {@code botName} as if replying to another player.
     */
    static boolean isSelfTalk(String botName, String chatMessage, String recentChatSnippet) {
        if (botName == null || botName.isBlank()) {
            return false;
        }
        String trimmedName = botName.trim();
        String lastSender = extractLastChatSender(recentChatSnippet);
        if (!lastSender.isEmpty() && lastSender.equalsIgnoreCase(trimmedName)) {
            return true;
        }
        return mentionsOwnName(trimmedName, chatMessage);
    }

    static String extractLastChatSender(String recentChatSnippet) {
        if (recentChatSnippet == null || recentChatSnippet.isBlank()) {
            return "";
        }
        String[] segments = recentChatSnippet.split("\\s*\\|\\s*|\\r?\\n");
        for (int i = segments.length - 1; i >= 0; i--) {
            String segment = segments[i] != null ? segments[i].trim() : "";
            if (segment.isEmpty()) {
                continue;
            }
            if (segment.startsWith("- ")) {
                segment = segment.substring(2).trim();
            }
            int colonIdx = segment.indexOf(':');
            if (colonIdx > 0) {
                return segment.substring(0, colonIdx).trim();
            }
        }
        return "";
    }

    static boolean mentionsOwnName(String botName, String chatMessage) {
        if (botName == null || botName.isBlank() || chatMessage == null || chatMessage.isBlank()) {
            return false;
        }
        Pattern selfMention = Pattern.compile(
                "(?i)(?:^|[\\s@,:;\"'\\(\\[])" + Pattern.quote(botName.trim()) + "(?:$|[\\s,:;!?.\"'\\]\\)])"
        );
        return selfMention.matcher(chatMessage).find();
    }

    /**
     * Generates local heuristic decisions using {@link ServerBehaviorProfile}, {@link ContextVector},
     * and configured {@code behavior-weights} when remote AI calls are unconfigured, rate-limited, or fail.
     */
    BatchDecisionResponse buildHeuristicFallback(BatchDecisionRequest request) {
        return buildHeuristicFallback(request, Map.of(), null);
    }

    BatchDecisionResponse buildHeuristicFallback(BatchDecisionRequest request,
                                                 Map<UUID, BotPersonaInfo> personaByBotId) {
        return buildHeuristicFallback(request, personaByBotId, null);
    }

    private BatchDecisionResponse buildHeuristicFallback(BatchDecisionRequest request,
                                                         Map<UUID, BotPersonaInfo> personaByBotId,
                                                         Map<UUID, Player> activeBotsById) {
        if (!config.isColdStartFallbackEnabled() || request == null || request.bots().isEmpty()) {
            return new BatchDecisionResponse(List.of());
        }
        Map<UUID, Player> resolvedBotsById = activeBotsById;
        if (resolvedBotsById == null && planController != null && config.isProactiveAutonomy()) {
            resolvedBotsById = collectActiveBotsMap();
        }
        ServerBehaviorProfile profile = request.serverProfile();
        List<BatchDecisionResponse.BotCommand> commands = new ArrayList<>(request.bots().size());

        for (BatchDecisionRequest.BotSnapshot bot : request.bots()) {
            BotPersonaInfo persona = resolvePersonaById(bot.botId(), personaByBotId);
            Player botEntity = resolveBotEntity(bot, resolvedBotsById);
            if (persona == null && botEntity != null) {
                persona = personaByBotId != null ? personaByBotId.get(botEntity.getUniqueId()) : null;
            }
            commands.add(chooseHeuristicCommand(bot, profile, request.serverTick(), persona, botEntity));
        }
        return new BatchDecisionResponse(commands);
    }

    private BatchDecisionResponse.BotCommand chooseHeuristicCommand(BatchDecisionRequest.BotSnapshot bot,
                                                                    ServerBehaviorProfile profile,
                                                                    long serverTick,
                                                                    BotPersonaInfo persona,
                                                                    Player botEntity) {
        ContextVector ctx = bot.context() != null
                ? bot.context()
                : new ContextVector(1.0, 1.0, 1.0, 0.0, 0.0, 0.0);

        double fleeWeight = resolveEffectiveWeight(StrategicState.FLEE, persona);
        double scaledRetreatThreshold = (fleeWeight <= 0.0)
                ? 0.0
                : Math.min(0.65, profile.getRetreatHealthThreshold() * Math.min(2.0, Math.sqrt(fleeWeight)));

        if (bot.activeReflex() == ReflexState.AMBUSHED
                || bot.activeReflex() == ReflexState.LOW_HEALTH_RETREAT
                || (fleeWeight > 0.0 && ctx.getHealthRatio() <= scaledRetreatThreshold)) {
            return new BatchDecisionResponse.BotCommand(
                    bot.botId(), StrategicState.FLEE,
                    null, null, null,
                    !bot.nearestEntityName().isBlank() ? bot.nearestEntityName() : null,
                    null, 60, 0.9, "heuristic:retreat"
            );
        }

        double eatWeight = resolveEffectiveWeight(StrategicState.EAT, persona);
        int approxFood = (int) Math.round(ctx.getFoodRatio() * 20.0);
        if (eatWeight > 0.0
                && approxFood <= profile.getEatFoodThreshold()
                && (ctx.getHeldItemCategory() >= 0.9 || approxFood <= Math.max(6, profile.getEatFoodThreshold() - 4))) {
            return new BatchDecisionResponse.BotCommand(
                    bot.botId(), StrategicState.EAT,
                    null, null, null, null, null,
                    40, 0.8, "heuristic:eat"
            );
        }

        double attackWeight = resolveEffectiveWeight(StrategicState.ATTACK, persona);
        boolean mobTargetingAllowed = config.isEnableMobTargeting();
        boolean nearestIsPlayer = ctx.getNearestEntityType() >= 0.9;
        boolean canTargetNearest = nearestIsPlayer || mobTargetingAllowed;
        if (attackWeight > 0.0
                && config.isAllowCombatDamage()
                && canTargetNearest
                && ctx.getNearestEntityType() >= 0.45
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

        BotPlanController controller = this.planController;
        if (controller != null && config.isProactiveAutonomy()) {
            UUID botUuid = resolveBotUuid(bot.botId(), botEntity);
            if (botUuid != null && !controller.hasPendingWork(botUuid)) {
                double gatherWeight = resolveEffectiveWeight(StrategicState.GATHER, persona);
                double wanderWeight = resolveEffectiveWeight(StrategicState.WANDER, persona);
                GoalType selectedGoal = controller.selectProactiveTask(
                        botUuid, botEntity, attackWeight, gatherWeight, wanderWeight, config.isAllowCombatDamage());
                List<BatchDecisionResponse.PlannedStep> proactiveSteps = controller.generateProactivePlanForGoal(
                        botUuid, botEntity, selectedGoal);
                if (proactiveSteps != null && !proactiveSteps.isEmpty()) {
                    BatchDecisionResponse.PlannedStep first = proactiveSteps.get(0);
                    String goalType = (selectedGoal != null && selectedGoal != GoalType.NONE)
                            ? selectedGoal.name()
                            : null;
                    String blueprintId = (selectedGoal != null && selectedGoal.isBuildGoal())
                            ? "tiny_shelter"
                            : null;
                    String targetEntity = first.targetEntity();
                    if ((targetEntity == null || targetEntity.isBlank()) && selectedGoal != null) {
                        targetEntity = defaultTargetEntityForGoal(selectedGoal);
                    }
                    int durationTicks = first.durationTicks() > 0 ? first.durationTicks() : 160;
                    String reason = !first.reason().isBlank() ? first.reason() : "proactive:autonomy";
                    AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                            "Generated proactive %d-step sequence for %s (first=%s, goal=%s, target=%s)",
                            proactiveSteps.size(),
                            !bot.botName().isBlank() ? bot.botName() : bot.botId(),
                            first.state().name(),
                            goalType != null ? goalType : "NONE",
                            targetEntity != null ? targetEntity : "none");
                    return new BatchDecisionResponse.BotCommand(
                            bot.botId(),
                            first.state(),
                            first.targetX(),
                            first.targetY(),
                            first.targetZ(),
                            targetEntity,
                            first.chatMessage(),
                            durationTicks,
                            0.5,
                            reason,
                            proactiveSteps,
                            goalType,
                            blueprintId
                    );
                }
            }
        }

        double wanderWeight = resolveEffectiveWeight(StrategicState.WANDER, persona);
        double lookWeight = resolveEffectiveWeight(StrategicState.LOOK_AROUND, persona) * profile.getIdleLookFrequency();
        double idleWeight = resolveEffectiveWeight(StrategicState.IDLE, persona) * profile.getIdleLookFrequency();
        double roamWeight = wanderWeight * Math.max(0.1, 1.0 - profile.getIdleLookFrequency());

        double total = lookWeight + idleWeight + roamWeight;
        StrategicState chosen;
        if (total <= 0.0) {
            chosen = StrategicState.IDLE;
        } else {
            double roll = (Math.abs((bot.botId() + ":" + serverTick).hashCode()) % 1000) / 1000.0;
            double scaled = roll * total;
            if (scaled < lookWeight) {
                chosen = StrategicState.LOOK_AROUND;
            } else if (scaled < lookWeight + idleWeight) {
                chosen = StrategicState.IDLE;
            } else {
                chosen = StrategicState.WANDER;
            }
        }

        return new BatchDecisionResponse.BotCommand(
                bot.botId(), chosen,
                null, null, null, null, null,
                80, 0.3, "heuristic:cold_start_roam"
        );
    }

    private static String defaultTargetEntityForGoal(GoalType goalType) {
        if (goalType == null) {
            return null;
        }
        return switch (goalType) {
            case HUNT_PLAYER -> "@mortal_player";
            case GATHER_WOOL -> "@sheep";
            case HARVEST_ANIMALS -> "@animal";
            case HUNT_MOBS -> "@hostile";
            case SOCIAL_FOLLOW -> "@player";
            default -> null;
        };
    }

    double resolveEffectiveWeight(StrategicState state, BotPersonaInfo persona) {
        double configWeight = config.getBehaviorWeight(state);
        if (persona == null || persona.traitWeights().isEmpty() || state == null) {
            return configWeight;
        }
        Map<String, Double> traits = persona.traitWeights();
        Double multiplier = traits.get(state.name().toLowerCase(Locale.ROOT));
        if (multiplier == null) {
            String category = mapStateToWeightCategory(state);
            multiplier = traits.get(category);
        }
        if (multiplier == null || !Double.isFinite(multiplier) || multiplier < 0.0) {
            return configWeight;
        }
        return Math.max(0.0, configWeight * multiplier);
    }

    private static String mapStateToWeightCategory(StrategicState state) {
        return switch (state) {
            case ATTACK -> "combat";
            case MINE, GATHER, BUILD -> "gather";
            case WANDER, MOVE_TO, FOLLOW -> "wander";
            case SOCIALIZE, CHAT -> "socialize";
            case FLEE -> "flee";
            case IDLE, LOOK_AROUND, EAT -> "idle";
        };
    }

    private BotPersonaInfo resolvePersona(Player bot) {
        Function<Player, BotPersonaInfo> provider = this.personaProvider;
        if (provider == null || bot == null) {
            return null;
        }
        try {
            return provider.apply(bot);
        } catch (Throwable t) {
            AiDebugTracer.trace(AiDebugTracer.Category.BEHAVIOR, logger,
                    "Persona provider failed for %s: %s", safeBotName(bot), t.getMessage());
            return null;
        }
    }

    private static BotPersonaInfo resolvePersonaById(String botId, Map<UUID, BotPersonaInfo> personaByBotId) {
        if (botId == null || botId.isBlank() || personaByBotId == null || personaByBotId.isEmpty()) {
            return null;
        }
        try {
            return personaByBotId.get(UUID.fromString(botId.trim()));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private BatchDecisionRequest.BotSnapshot buildSnapshot(Player bot,
                                                           String reason,
                                                           String chatSnippet,
                                                           BotPersonaInfo persona) {
        UUID botId = bot.getUniqueId();
        String botName = safeBotName(bot);
        StrategicState currentState = decisionApplier.getCurrentStrategicState(botId);
        ReflexState activeReflex = decisionApplier.getCurrentReflexState(botId);

        double healthRatio = computeHealthRatio(bot);
        double foodRatio = clampUnit(bot.getFoodLevel() / 20.0);
        ContextVector.HeldItemCategory heldCategory =
                BotPerceptionService.classifyHeldItem(BotPerceptionService.getMainHandMaterial(bot));

        Location loc = safeLocation(bot);
        World world = safeWorld(bot, loc);
        String worldName = (world != null && world.getName() != null) ? world.getName() : "world";
        double x = loc != null ? loc.getX() : 0.0;
        double y = loc != null ? loc.getY() : 64.0;
        double z = loc != null ? loc.getZ() : 0.0;
        String biomeName = BotPerceptionService.resolveBiomeName(world, loc);
        boolean frontBlocked = BotPerceptionService.isFrontBlocked(loc);

        BotPerceptionService.NearestEntityInfo nearest =
                BotPerceptionService.scanNearestEntity(bot, ENTITY_SCAN_RADIUS, ENTITY_SCAN_VERTICAL);

        ContextVector context = new ContextVector(
                healthRatio,
                foodRatio,
                nearest.normalizedDistance(),
                nearest.entityTypeWeight(),
                frontBlocked,
                heldCategory
        );

        String equipmentSummary = BotPerceptionService.summarizeEquipment(bot);
        String personality = (persona != null) ? persona.personality() : "";
        String speakingStyle = (persona != null) ? persona.speakingStyle() : "";
        BotPlanController controller = this.planController;
        String recentActionLog = (controller != null) ? safeTrim(controller.formatMemoryForPrompt(botId)) : "";
        String activeGoalSummary = (controller != null) ? safeTrim(controller.formatActiveGoalSummary(botId)) : "";

        return new BatchDecisionRequest.BotSnapshot(
                botId.toString(),
                botName,
                personality,
                speakingStyle,
                equipmentSummary,
                currentState,
                activeReflex,
                reason,
                context,
                worldName,
                x, y, z,
                biomeName,
                nearest.entityName(),
                chatSnippet,
                recentActionLog,
                activeGoalSummary
        );
    }

    static boolean isUrgentInterruptReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return false;
        }
        String upper = reason.trim().toUpperCase(Locale.ROOT);
        return upper.contains("DAMAGED")
                || upper.contains("AMBUSHED")
                || upper.contains("LOW_HEALTH")
                || upper.contains("COLLAB_BUILD")
                || upper.contains("PLAN_INTERRUPTED")
                || upper.contains("MANUAL_DISPATCH");
    }

    private Map<UUID, Player> collectActiveBotsMap() {
        Collection<Player> activeBotsRaw;
        try {
            activeBotsRaw = activeBotsSupplier.get();
        } catch (Throwable ignored) {
            return Map.of();
        }
        if (activeBotsRaw == null || activeBotsRaw.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Player> map = new HashMap<>(activeBotsRaw.size());
        for (Player bot : activeBotsRaw) {
            if (bot != null && bot.getUniqueId() != null) {
                map.put(bot.getUniqueId(), bot);
            }
        }
        return map;
    }

    private static Player resolveBotEntity(BatchDecisionRequest.BotSnapshot snapshot, Map<UUID, Player> activeBotsById) {
        if (snapshot == null || activeBotsById == null || activeBotsById.isEmpty()) {
            return null;
        }
        if (!snapshot.botId().isBlank()) {
            try {
                Player direct = activeBotsById.get(UUID.fromString(snapshot.botId().trim()));
                if (direct != null) {
                    return direct;
                }
            } catch (IllegalArgumentException ignored) {
                // Fall back to botName / botId matching
            }
        }
        String nameToMatch = !snapshot.botName().isBlank() ? snapshot.botName() : snapshot.botId();
        if (!nameToMatch.isBlank()) {
            for (Player candidate : activeBotsById.values()) {
                String candidateName = safeBotName(candidate);
                if (!candidateName.isBlank() && candidateName.equalsIgnoreCase(nameToMatch)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static UUID resolveBotUuid(String botId, Player botEntity) {
        if (botEntity != null && botEntity.getUniqueId() != null) {
            return botEntity.getUniqueId();
        }
        if (botId == null || botId.isBlank()) {
            return null;
        }
        String trimmed = botId.trim();
        try {
            return UUID.fromString(trimmed);
        } catch (IllegalArgumentException ignored) {
            return UUID.nameUUIDFromBytes(trimmed.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String safeBotName(Player bot) {
        if (bot == null) {
            return "";
        }
        try {
            return bot.getName() != null ? bot.getName() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static double computeHealthRatio(Player bot) {
        try {
            double maxHealth = BotPerceptionService.resolveMaxHealth(bot);
            return clampUnit(bot.getHealth() / maxHealth);
        } catch (Throwable ignored) {
            return 1.0;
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

    static Collection<Player> collectOnlineBotPlayers(FakePlayerManager fakePlayerManager) {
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
            if (entity != null && entity.isOnline() && !isBotDeadSafe(entity)) {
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

    private boolean isBotAliveAndEligible(Player bot) {
        if (bot == null || bot.getUniqueId() == null) {
            return false;
        }
        if (isBotDeadSafe(bot)) {
            return false;
        }
        try {
            if (bot.getHealth() <= 0.0) {
                return false;
            }
        } catch (Throwable ignored) {
            // Partial test mocks may throw from getHealth(); treat as alive unless isDead() is true.
        }
        Predicate<UUID> predicate = this.botEligibilityPredicate;
        if (predicate != null) {
            try {
                if (!predicate.test(bot.getUniqueId())) {
                    return false;
                }
            } catch (Throwable ignored) {
                return false;
            }
        }
        return true;
    }

    private static boolean isBotDeadSafe(Player bot) {
        try {
            return bot.isDead();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isExecutingDefensiveOrCombatState(UUID botId) {
        StrategicState strategic = safeStrategicState(botId);
        if (strategic == StrategicState.FLEE
                || strategic == StrategicState.EAT
                || strategic == StrategicState.ATTACK) {
            return true;
        }
        ReflexState reflex = safeReflexState(botId);
        return reflex == ReflexState.AMBUSHED || reflex == ReflexState.LOW_HEALTH_RETREAT;
    }

    private StrategicState safeStrategicState(UUID botId) {
        try {
            StrategicState state = decisionApplier.getCurrentStrategicState(botId);
            return state != null ? state : StrategicState.IDLE;
        } catch (Throwable ignored) {
            return StrategicState.IDLE;
        }
    }

    private ReflexState safeReflexState(UUID botId) {
        try {
            ReflexState reflex = decisionApplier.getCurrentReflexState(botId);
            return reflex != null ? reflex : ReflexState.NONE;
        } catch (Throwable ignored) {
            return ReflexState.NONE;
        }
    }

    private static final class SkipLogThrottle {
        private long lastLoggedTick = Long.MIN_VALUE;
        private String lastSignature = null;
        private int suppressedCount = 0;

        synchronized void logOrSuppress(AiDebugTracer.Category category,
                                        Logger logger,
                                        long currentTick,
                                        String signature,
                                        String message) {
            if (!AiDebugTracer.isEnabled()) {
                return;
            }
            boolean stateChanged = !Objects.equals(lastSignature, signature);
            boolean intervalElapsed = (lastLoggedTick == Long.MIN_VALUE)
                    || (currentTick - lastLoggedTick >= SKIP_LOG_THROTTLE_TICKS);
            if (stateChanged || intervalElapsed) {
                String finalMsg = (suppressedCount > 0)
                        ? message + " (suppressed=" + suppressedCount + ")"
                        : message;
                AiDebugTracer.trace(category, logger, "%s", finalMsg);
                lastLoggedTick = currentTick;
                lastSignature = signature;
                suppressedCount = 0;
            } else {
                suppressedCount++;
            }
        }

        synchronized void flushCleared(AiDebugTracer.Category category,
                                       Logger logger,
                                       long currentTick,
                                       String clearLabel) {
            if (suppressedCount > 0 && AiDebugTracer.isEnabled()) {
                AiDebugTracer.trace(category, logger,
                        "%s cleared after suppressing %d repeat log(s) (tick=%d)",
                        clearLabel, suppressedCount, currentTick);
            }
            suppressedCount = 0;
            lastSignature = null;
        }

        synchronized boolean hasSuppressed() {
            return suppressedCount > 0;
        }

        synchronized void reset() {
            lastLoggedTick = Long.MIN_VALUE;
            lastSignature = null;
            suppressedCount = 0;
        }
    }

    boolean isBatchInFlight() {
        return batchInFlight.get();
    }
}
