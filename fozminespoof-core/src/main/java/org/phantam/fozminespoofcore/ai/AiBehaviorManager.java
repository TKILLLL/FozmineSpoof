package org.phantam.fozminespoofcore.ai;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.client.AiApiClient;
import org.phantam.fozminespoofcore.ai.client.MultiBotAiDispatcher;
import org.phantam.fozminespoofcore.ai.client.ProfileLearnerService;
import org.phantam.fozminespoofcore.ai.collector.LocalBehaviorBank;
import org.phantam.fozminespoofcore.ai.collector.PlayerBehaviorCollector;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.executor.BotReflexMonitor;
import org.phantam.fozminespoofcore.ai.executor.equipment.BotEquipmentManager;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.perception.BotPerceptionService;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;
import org.phantam.fozminespoofcore.ai.world.BotSurvivalLifecycleHandler;
import org.phantam.fozminespoofcore.ai.world.BotWorldDistributor;
import org.phantam.fozminespoofcore.ai.world.LoadedChunkSafeLocator;
import org.phantam.fozminespoofcore.ai.world.StaggeredWorldPlacementQueue;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.chat.ai.AiLanguageService;
import org.phantam.fozminespoofcore.chat.ai.AiOutputSanitizer;
import org.phantam.fozminespoofcore.chat.ai.AiPersonalityManager;
import org.phantam.fozminespoofcore.chat.ai.BehaviorTraitProfile;
import org.phantam.fozminespoofcore.chat.ai.ServerContextTracker;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Top-level lifecycle coordinator for the AI behavior &amp; human-motion engine.
 * Wires configuration, shared traffic controller, behavior bank, passive collector,
 * profile learner, multi-bot dispatcher, motion humanizer, tick executor, reflex monitor,
 * world distributor, survival lifecycle handler, personality traits, and chat delegation.
 */
public class AiBehaviorManager {

    private static final String PROFILE_FILE_NAME = "server_profile.json";
    private static final double CONTEXT_ENTITY_SCAN_RADIUS = 16.0;
    private static final long LIVE_SITUATION_REFRESH_TICKS = 20L;

    private final FozmineSpoofCore plugin;
    private final Logger logger;
    private final AiBehaviorConfig config;
    private final LocalBehaviorBank bank;
    private final PlayerBehaviorCollector collector;
    private final AiApiClient apiClient;
    private final ProfileLearnerService learner;
    private final BotMotionHumanizer humanizer;
    private final BotActionExecutor executor;
    private final MultiBotAiDispatcher dispatcher;
    private final BotReflexMonitor reflexMonitor;
    private final LoadedChunkSafeLocator safeLocator;
    private final StaggeredWorldPlacementQueue placementQueue;
    private final BotWorldDistributor worldDistributor;
    private final BotSurvivalLifecycleHandler survivalLifecycleHandler;
    private final AiPersonalityManager personalityManager;
    private final AiLanguageService languageService;
    private final AiChatProcessor aiChatProcessor;
    private final BotPlanController planController;
    private final Supplier<Collection<Player>> onlineBotsSupplier;
    private final Listener collaborativeBuildListener = new CollaboratorBuildListener();
    private final ConcurrentHashMap<UUID, String> cachedLiveSituations = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> lastSituationRefreshTick = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, UUID> cachedBotIdsByName = new ConcurrentHashMap<>();

    private volatile boolean runtimeEnabled;
    private volatile boolean started = false;
    private volatile boolean reflexListenerRegistered = false;
    private volatile boolean survivalListenerRegistered = false;
    private volatile boolean collaborativeListenerRegistered = false;
    private volatile BukkitTask tickTask;
    private long situationTickCounter = 0L;

    public AiBehaviorManager(FozmineSpoofCore plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.logger = plugin.getLogger();
        AiBehaviorConfig sharedConfig = plugin.getAiBehaviorConfig();
        this.config = (sharedConfig != null) ? sharedConfig : new AiBehaviorConfig(plugin, plugin.getAiConfig());
        this.bank = new LocalBehaviorBank(this.config, this.logger);
        this.collector = new PlayerBehaviorCollector(plugin, this.config, this.bank);
        this.apiClient = new AiApiClient(this.config, this.logger, plugin.getAiTrafficController());
        this.learner = new ProfileLearnerService(this.config, this.bank, this.apiClient, this.logger);
        this.humanizer = new BotMotionHumanizer(this.config, this.bank, this.learner);
        this.executor = new BotActionExecutor(this.config, plugin.getConfigManager(), this.humanizer, this.logger);
        this.dispatcher = new MultiBotAiDispatcher(
                plugin,
                this.config,
                this.apiClient,
                this.learner,
                this.executor,
                plugin.getFakePlayerManager(),
                plugin.getServerContextTracker(),
                this.logger
        );
        this.reflexMonitor = new BotReflexMonitor(
                this.config,
                this.learner,
                this.dispatcher,
                this.executor,
                this.executor.getWorldAdapter(),
                this::isActiveBotUuid,
                this.logger
        );
        this.safeLocator = new LoadedChunkSafeLocator(this.config, this::isActiveBotUuid, this.logger);
        this.placementQueue = new StaggeredWorldPlacementQueue(this.config, this.safeLocator, this.logger);
        this.worldDistributor = new BotWorldDistributor(
                this.config,
                plugin.getConfigManager(),
                this.placementQueue,
                this.logger
        );
        this.survivalLifecycleHandler = new BotSurvivalLifecycleHandler(
                this.config,
                this.worldDistributor,
                createBridgeMortalController(plugin),
                this::isActiveBotUuid,
                plugin,
                this::onBotDeathReset,
                this.logger
        );
        this.personalityManager = plugin.getAiPersonalityManager();
        this.languageService = plugin.getAiLanguageService();
        this.aiChatProcessor = plugin.getAiChatProcessor();
        this.planController = new BotPlanController(this.config, this.logger);
        this.onlineBotsSupplier = () -> collectOnlineBots(plugin.getFakePlayerManager());
        this.runtimeEnabled = this.config.isEnabled();

        wirePersonaAndChatIntegration();
    }

    AiBehaviorManager(FozmineSpoofCore plugin,
                      AiBehaviorConfig config,
                      LocalBehaviorBank bank,
                      PlayerBehaviorCollector collector,
                      AiApiClient apiClient,
                      ProfileLearnerService learner,
                      MultiBotAiDispatcher dispatcher,
                      BotMotionHumanizer humanizer,
                      BotActionExecutor executor,
                      BotReflexMonitor reflexMonitor,
                      Supplier<Collection<Player>> onlineBotsSupplier) {
        this(plugin, config, bank, collector, apiClient, learner, dispatcher, humanizer, executor, reflexMonitor,
                null, null, null, null, null, null, null, null, onlineBotsSupplier);
    }

    AiBehaviorManager(FozmineSpoofCore plugin,
                      AiBehaviorConfig config,
                      LocalBehaviorBank bank,
                      PlayerBehaviorCollector collector,
                      AiApiClient apiClient,
                      ProfileLearnerService learner,
                      MultiBotAiDispatcher dispatcher,
                      BotMotionHumanizer humanizer,
                      BotActionExecutor executor,
                      BotReflexMonitor reflexMonitor,
                      LoadedChunkSafeLocator safeLocator,
                      StaggeredWorldPlacementQueue placementQueue,
                      BotWorldDistributor worldDistributor,
                      BotSurvivalLifecycleHandler survivalLifecycleHandler,
                      AiPersonalityManager personalityManager,
                      AiLanguageService languageService,
                      AiChatProcessor aiChatProcessor,
                      Supplier<Collection<Player>> onlineBotsSupplier) {
        this(plugin, config, bank, collector, apiClient, learner, dispatcher, humanizer, executor, reflexMonitor,
                safeLocator, placementQueue, worldDistributor, survivalLifecycleHandler,
                personalityManager, languageService, aiChatProcessor, null, onlineBotsSupplier);
    }

    AiBehaviorManager(FozmineSpoofCore plugin,
                      AiBehaviorConfig config,
                      LocalBehaviorBank bank,
                      PlayerBehaviorCollector collector,
                      AiApiClient apiClient,
                      ProfileLearnerService learner,
                      MultiBotAiDispatcher dispatcher,
                      BotMotionHumanizer humanizer,
                      BotActionExecutor executor,
                      BotReflexMonitor reflexMonitor,
                      LoadedChunkSafeLocator safeLocator,
                      StaggeredWorldPlacementQueue placementQueue,
                      BotWorldDistributor worldDistributor,
                      BotSurvivalLifecycleHandler survivalLifecycleHandler,
                      AiPersonalityManager personalityManager,
                      AiLanguageService languageService,
                      AiChatProcessor aiChatProcessor,
                      BotPlanController planController,
                      Supplier<Collection<Player>> onlineBotsSupplier) {
        this.plugin = plugin;
        this.logger = plugin != null ? plugin.getLogger() : Logger.getLogger(AiBehaviorManager.class.getName());
        this.config = Objects.requireNonNull(config, "config");
        this.bank = Objects.requireNonNull(bank, "bank");
        this.collector = Objects.requireNonNull(collector, "collector");
        this.apiClient = Objects.requireNonNull(apiClient, "apiClient");
        this.learner = Objects.requireNonNull(learner, "learner");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.humanizer = Objects.requireNonNull(humanizer, "humanizer");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.reflexMonitor = Objects.requireNonNull(reflexMonitor, "reflexMonitor");
        this.onlineBotsSupplier = onlineBotsSupplier != null ? onlineBotsSupplier : List::of;

        this.safeLocator = (safeLocator != null)
                ? safeLocator
                : new LoadedChunkSafeLocator(this.config, this::isActiveBotUuid, this.logger);
        this.placementQueue = (placementQueue != null)
                ? placementQueue
                : new StaggeredWorldPlacementQueue(this.config, this.safeLocator, this.logger);
        this.worldDistributor = (worldDistributor != null)
                ? worldDistributor
                : new BotWorldDistributor(this.config,
                        plugin != null ? plugin.getConfigManager() : null,
                        this.placementQueue,
                        this.logger);
        this.survivalLifecycleHandler = (survivalLifecycleHandler != null)
                ? survivalLifecycleHandler
                : new BotSurvivalLifecycleHandler(
                        this.config,
                        this.worldDistributor,
                        createBridgeMortalController(plugin),
                        this::isActiveBotUuid,
                        (delay, task) -> {
                            if (task != null) task.run();
                        },
                        this::onBotDeathReset,
                        this.logger
                );
        this.personalityManager = (personalityManager != null)
                ? personalityManager
                : (plugin != null ? plugin.getAiPersonalityManager() : null);
        this.languageService = (languageService != null)
                ? languageService
                : (plugin != null ? plugin.getAiLanguageService() : null);
        this.aiChatProcessor = (aiChatProcessor != null)
                ? aiChatProcessor
                : (plugin != null ? plugin.getAiChatProcessor() : null);
        this.planController = (planController != null)
                ? planController
                : new BotPlanController(this.config, this.logger);
        this.runtimeEnabled = config.isEnabled();

        wirePersonaAndChatIntegration();
    }

    private void wirePersonaAndChatIntegration() {
        this.executor.setPlanController(this.planController);
        this.dispatcher.setPlanController(this.planController);
        this.dispatcher.setActiveBotsSupplier(this::getOnlineActiveBots);
        this.dispatcher.setBotEligibilityPredicate(this::isBotEligibleForRuntime);
        this.worldDistributor.setLiveBotLookup(uuid -> findOnlineBot(uuid, null));
        this.survivalLifecycleHandler.setRespawnCallback(bot -> {
            if (bot != null) {
                this.dispatcher.markDirty(bot, "RESPAWN");
            }
        });
        if (this.personalityManager != null) {
            this.dispatcher.setPersonaProvider(this::resolvePersonaInfo);
            this.personalityManager.setLiveSituationSupplier(this::resolveLiveSituation);
        }
        this.dispatcher.setBehaviorChatDispatcher(this::handleBehaviorChat);
        this.executor.setBehaviorChatHandler((bot, msg) -> handleBehaviorChat(bot, msg));
    }

    /**
     * Starts all AI behavior subsystems when enabled, respecting the default {@code enabled: false} opt-in.
     */
    public synchronized void start() {
        if (!runtimeEnabled) {
            DebugLogger.log(logger, "AiBehaviorManager: start() skipped because AI behavior is disabled.");
            return;
        }
        if (started) {
            return;
        }

        for (String warning : config.collectDiagnostics()) {
            logger.warning("[AI-Behavior] " + warning);
        }

        collector.start();
        learner.start();
        dispatcher.start();

        if (plugin != null && plugin.isEnabled()) {
            worldDistributor.start(plugin);
            if (!reflexListenerRegistered) {
                Bukkit.getPluginManager().registerEvents(reflexMonitor, plugin);
                reflexListenerRegistered = true;
            }
            if (!survivalListenerRegistered) {
                Bukkit.getPluginManager().registerEvents(survivalLifecycleHandler, plugin);
                survivalListenerRegistered = true;
            }
            if (!collaborativeListenerRegistered) {
                Bukkit.getPluginManager().registerEvents(collaborativeBuildListener, plugin);
                collaborativeListenerRegistered = true;
            }
            long reflexInterval = Math.max(1L, config.getReflexIntervalTicks());
            tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickActiveBots, 1L, reflexInterval);
        }

        List<Player> activeBots = getOnlineActiveBots();
        if (!activeBots.isEmpty()) {
            for (Player bot : activeBots) {
                ensurePersonaAssigned(bot);
                syncSurvivalModeForBot(bot);
            }
            worldDistributor.distributeOnlineBots(activeBots);
        }

        started = true;
        AiDebugTracer.trace(AiDebugTracer.Category.CONFIG, logger,
                "AiBehaviorManager started (provider=%s, bankClips=%d, godMode=%s, autoDistribute=%s)",
                config.getEffectiveProvider(), bank.size(), config.isGodMode(), config.isAutoDistribute());
    }

    /**
     * Reloads {@code ai-config.yml} and synchronizes runtime tasks, listeners, survival mode,
     * and world placement accordingly.
     */
    public synchronized void reload() {
        config.reload();
        applyReloadedConfig();
    }

    /**
     * Synchronizes runtime tasks, listeners, survival mode, and world placement against the
     * already-reloaded {@link AiBehaviorConfig} without reloading {@code ai-config.yml} twice.
     */
    public synchronized void applyReloadedConfig() {
        boolean wasEnabled = this.runtimeEnabled;
        boolean nextEnabled = config.isEnabled();

        if (!nextEnabled) {
            stopRuntimeSubsystems(wasEnabled);
            runtimeEnabled = false;
            return;
        }

        stopRuntimeSubsystems(false);
        runtimeEnabled = true;
        start();

        if (wasEnabled && config.isRebalanceOnReload()) {
            for (Player bot : getOnlineActiveBots()) {
                worldDistributor.enqueueBotPlacement(bot);
            }
        }
    }

    /**
     * Updates runtime activation (for {@code /spoof ai toggle}) without modifying {@code ai-config.yml} on disk.
     */
    public synchronized void setRuntimeEnabled(boolean enabled) {
        boolean wasEnabled = this.runtimeEnabled;
        this.runtimeEnabled = enabled;
        config.setEnabled(enabled);
        if (enabled) {
            if (!started) {
                start();
            }
        } else {
            stopRuntimeSubsystems(wasEnabled || started);
        }
    }

    public boolean isRuntimeEnabled() {
        return runtimeEnabled;
    }

    public boolean isStarted() {
        return started;
    }

    /**
     * Gracefully stops all tasks, unregisters listeners, restores bots to god-mode if active,
     * flushes behavior data atomically, and shuts down the HTTP client.
     */
    public synchronized void shutdown() {
        boolean wasStartedOrEnabled = started || runtimeEnabled;
        runtimeEnabled = false;
        stopTickAndListeners();
        worldDistributor.stop();
        if (wasStartedOrEnabled) {
            returnBotsToBotWorldSafely();
        }
        started = false;

        try {
            collector.flushBlockingOnShutdown();
        } catch (Exception e) {
            logger.log(Level.WARNING, "[AiBehaviorManager] Error flushing collector on shutdown: " + e.getMessage(), e);
        }

        try {
            learner.stop();
            saveProfileAtomically();
        } catch (Exception e) {
            logger.log(Level.WARNING, "[AiBehaviorManager] Error stopping learner on shutdown: " + e.getMessage(), e);
        }

        try {
            dispatcher.stop();
        } catch (Exception e) {
            logger.log(Level.WARNING, "[AiBehaviorManager] Error stopping dispatcher on shutdown: " + e.getMessage(), e);
        }

        executor.clearAll();
        reflexMonitor.clearAll();
        humanizer.clear();
        planController.clear();
        clearCachedSituations();

        try {
            apiClient.shutdown();
        } catch (Exception e) {
            logger.log(Level.WARNING, "[AiBehaviorManager] Error shutting down AI API client: " + e.getMessage(), e);
        }
    }

    /**
     * Initializes persona, survival mode, and staggered world placement when a bot spawns while AI behavior is active.
     */
    public void onBotSpawn(Player bot) {
        if (bot == null || !started || !runtimeEnabled || isExcludedHelperBot(bot)) {
            return;
        }
        ensurePersonaAssigned(bot);
        syncSurvivalModeForBot(bot);
        worldDistributor.enqueueBotPlacement(bot);
        dispatcher.markDirty(bot, "SPAWN");
    }

    /**
     * Cleans up per-bot runtime state when a fake player despawns or quits.
     */
    public void onBotDespawn(UUID botId) {
        if (botId == null) {
            return;
        }
        clearCachedSituation(botId);
        dispatcher.removeBot(botId);
        executor.removeBot(botId);
        reflexMonitor.removeBot(botId);
        humanizer.removeBot(botId);
        planController.removeBot(botId);
        worldDistributor.onBotDespawn(botId);
        survivalLifecycleHandler.onBotDespawn(botId);
    }

    /**
     * Flushes queued collector samples, writes {@code learned_data.bin}, and persists {@code server_profile.json}.
     */
    public CompletableFuture<Boolean> saveAllAsync() {
        return collector.flushAsync().thenApply(bankSaved -> {
            boolean profileSaved = saveProfileAtomically();
            return Boolean.TRUE.equals(bankSaved) && profileSaved;
        });
    }

    /**
     * Runs one main-thread tick of reflex evaluation and motion/action execution across active-world online bots.
     */
    void tickActiveBots() {
        if (!runtimeEnabled) {
            return;
        }
        Collection<Player> onlineBots = onlineBotsSupplier.get();
        if (onlineBots == null || onlineBots.isEmpty()) {
            return;
        }
        long step = Math.max(1L, config.getReflexIntervalTicks());
        situationTickCounter += step;
        long currentTick = situationTickCounter;

        List<Player> activeBots = new ArrayList<>(onlineBots.size());
        for (Player bot : onlineBots) {
            if (isRuntimeActiveBot(bot) && isBotInActiveWorld(bot)) {
                activeBots.add(bot);
            }
        }
        if (activeBots.isEmpty()) {
            return;
        }
        reflexMonitor.evaluateAll(activeBots);
        executor.tickAll(activeBots);
        refreshCachedLiveSituations(activeBots, currentTick);
    }

    /**
     * Computes a live normalized {@link ContextVector} snapshot for diagnostics/inspection commands.
     */
    public ContextVector buildBotContext(Player bot) {
        return BotPerceptionService.buildContextVector(bot, CONTEXT_ENTITY_SCAN_RADIUS, 8.0);
    }

    public List<Player> getOnlineActiveBots() {
        Collection<Player> bots = onlineBotsSupplier.get();
        if (bots == null || bots.isEmpty()) {
            return List.of();
        }
        List<Player> result = new ArrayList<>(bots.size());
        for (Player bot : bots) {
            if (isRuntimeActiveBot(bot)) {
                result.add(bot);
            }
        }
        return List.copyOf(result);
    }

    private boolean isRuntimeActiveBot(Player bot) {
        if (bot == null || isExcludedHelperBot(bot) || isBotDeadSafe(bot)) {
            return false;
        }
        UUID botId = bot.getUniqueId();
        if (botId != null) {
            if (survivalLifecycleHandler.isRespawnPending(botId) || placementQueue.isPending(botId)) {
                return false;
            }
        }
        return true;
    }

    boolean isBotEligibleForRuntime(UUID botId) {
        if (botId == null || !isActiveBotUuid(botId)) {
            return false;
        }
        if (survivalLifecycleHandler.isRespawnPending(botId) || placementQueue.isPending(botId)) {
            return false;
        }
        Player bot = findOnlineBot(botId, null);
        return bot == null || !isBotDeadSafe(bot);
    }

    private static boolean isBotDeadSafe(Player bot) {
        try {
            return bot.isDead();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Returns {@code true} when {@code survival.exclude-helper-bot} is active and {@code bot} matches
     * the configured AI helper bot name.
     */
    public boolean isExcludedHelperBot(Player bot) {
        return bot != null && isExcludedHelperBotName(bot.getName());
    }

    /**
     * Returns {@code true} when {@code survival.exclude-helper-bot} is active and {@code botName} matches
     * the configured AI helper bot name.
     */
    public boolean isExcludedHelperBotName(String botName) {
        if (!config.isExcludeHelperBot() || botName == null || botName.isBlank()) {
            return false;
        }
        AiConfig aiConfig = (plugin != null) ? plugin.getAiConfig() : null;
        if (aiConfig == null || !aiConfig.isAiHelpEnabled()) {
            return false;
        }
        String helperName = aiConfig.getAiHelpBotName();
        return helperName != null && !helperName.isBlank() && botName.trim().equalsIgnoreCase(helperName.trim());
    }

    public boolean isMortalMode(UUID botId) {
        if (botId == null) {
            return false;
        }
        FozminespoofApi bridge = (plugin != null) ? plugin.getBridge() : null;
        if (bridge != null) {
            return bridge.isBotMortalMode(botId);
        }
        return survivalLifecycleHandler.isSurvivalInitialized(botId) && !config.isGodMode();
    }

    // --- Internal Integration Helpers ---

    private void stopRuntimeSubsystems(boolean returnBotsToBotWorld) {
        stopTickAndListeners();
        worldDistributor.stop();
        placementQueue.clear();
        survivalLifecycleHandler.clear();
        started = false;
        try {
            collector.stop();
        } catch (Exception e) {
            logger.log(Level.WARNING, "[AiBehaviorManager] Error stopping collector: " + e.getMessage(), e);
        }
        try {
            learner.stop();
        } catch (Exception e) {
            logger.log(Level.WARNING, "[AiBehaviorManager] Error stopping learner: " + e.getMessage(), e);
        }
        try {
            dispatcher.stop();
        } catch (Exception e) {
            logger.log(Level.WARNING, "[AiBehaviorManager] Error stopping dispatcher: " + e.getMessage(), e);
        }
        executor.clearAll();
        reflexMonitor.clearAll();
        humanizer.clear();
        planController.clear();
        clearCachedSituations();
        if (returnBotsToBotWorld) {
            returnBotsToBotWorldSafely();
        }
    }

    private void returnBotsToBotWorldSafely() {
        try {
            worldDistributor.returnBotsToBotWorld(onlineBotsSupplier.get());
        } catch (Exception e) {
            logger.log(Level.WARNING, "[AiBehaviorManager] Error returning bots to botworld: " + e.getMessage(), e);
        }
    }

    private void stopTickAndListeners() {
        BukkitTask task = this.tickTask;
        this.tickTask = null;
        if (task != null) {
            task.cancel();
        }
        if (reflexListenerRegistered) {
            try {
                HandlerList.unregisterAll(reflexMonitor);
            } catch (Exception ignored) {
            }
            reflexListenerRegistered = false;
        }
        if (survivalListenerRegistered) {
            try {
                HandlerList.unregisterAll(survivalLifecycleHandler);
            } catch (Exception ignored) {
            }
            survivalListenerRegistered = false;
        }
        if (collaborativeListenerRegistered) {
            try {
                HandlerList.unregisterAll(collaborativeBuildListener);
            } catch (Exception ignored) {
            }
            collaborativeListenerRegistered = false;
        }
    }

    private void syncSurvivalModeForBot(Player bot) {
        if (bot == null) {
            return;
        }
        if (!config.isGodMode()) {
            survivalLifecycleHandler.applySurvivalMode(bot);
        } else {
            survivalLifecycleHandler.restoreGodMode(bot);
        }
    }

    private void ensurePersonaAssigned(Player bot) {
        if (personalityManager == null || bot == null) {
            return;
        }
        personalityManager.assignProfileIfMissing(bot.getUniqueId(), bot.getName());
    }

    private MultiBotAiDispatcher.BotPersonaInfo resolvePersonaInfo(Player bot) {
        if (personalityManager == null || bot == null) {
            return new MultiBotAiDispatcher.BotPersonaInfo("", "");
        }
        UUID botId = bot.getUniqueId();
        String botName = bot.getName();
        AiPersonalityManager.BotProfile profile = personalityManager.getProfile(botId, botName);
        BehaviorTraitProfile traits = personalityManager.getBehaviorTraitProfile(botId, botName);
        Map<StrategicState, Double> merged = traits.mergedWith(config).toBehaviorWeightsMap();
        Map<String, Double> weightMap = new LinkedHashMap<>(merged.size());
        for (Map.Entry<StrategicState, Double> entry : merged.entrySet()) {
            weightMap.put(entry.getKey().name(), entry.getValue());
        }
        return new MultiBotAiDispatcher.BotPersonaInfo(profile.personality(), profile.speakingStyle(), weightMap);
    }

    private void refreshCachedLiveSituations(List<Player> activeBots, long currentTick) {
        for (Player bot : activeBots) {
            if (bot == null) {
                continue;
            }
            UUID botId = bot.getUniqueId();
            if (botId == null) {
                continue;
            }
            Long lastTick = lastSituationRefreshTick.get(botId);
            if (lastTick != null && (currentTick - lastTick) < LIVE_SITUATION_REFRESH_TICKS) {
                continue;
            }
            String situation = buildLiveSituation(bot);
            cachedLiveSituations.put(botId, situation);
            String botName = bot.getName();
            if (botName != null && !botName.isBlank()) {
                cachedBotIdsByName.put(botName.toLowerCase(Locale.ROOT), botId);
            }
            lastSituationRefreshTick.put(botId, currentTick);
        }
    }

    private String buildLiveSituation(Player bot) {
        String env = BotPerceptionService.describeEnvironment(bot);
        StrategicState state = (bot.getUniqueId() != null)
                ? executor.getCurrentStrategicState(bot.getUniqueId())
                : StrategicState.IDLE;
        if (state == null) {
            state = StrategicState.IDLE;
        }
        return env + " | Action: " + state.name();
    }

    private void clearCachedSituation(UUID botId) {
        if (botId == null) {
            return;
        }
        cachedLiveSituations.remove(botId);
        lastSituationRefreshTick.remove(botId);
        cachedBotIdsByName.values().removeIf(botId::equals);
    }

    private void clearCachedSituations() {
        cachedLiveSituations.clear();
        lastSituationRefreshTick.clear();
        cachedBotIdsByName.clear();
        situationTickCounter = 0L;
    }

    String resolveLiveSituation(UUID uuid, String botName) {
        if (uuid != null) {
            String cached = cachedLiveSituations.get(uuid);
            if (cached != null) {
                return cached;
            }
        } else if (botName != null && !botName.isBlank()) {
            UUID mappedUuid = cachedBotIdsByName.get(botName.toLowerCase(Locale.ROOT));
            if (mappedUuid != null) {
                String cached = cachedLiveSituations.get(mappedUuid);
                if (cached != null) {
                    return cached;
                }
            }
        }

        if (Bukkit.getServer() != null && !Bukkit.isPrimaryThread()) {
            return null;
        }

        Player bot = findOnlineBot(uuid, botName);
        if (bot == null) {
            return null;
        }
        if (uuid == null && bot.getUniqueId() != null) {
            String cached = cachedLiveSituations.get(bot.getUniqueId());
            if (cached != null) {
                return cached;
            }
        }
        String situation = buildLiveSituation(bot);
        UUID resolvedId = bot.getUniqueId();
        if (resolvedId != null) {
            cachedLiveSituations.put(resolvedId, situation);
            String resolvedName = bot.getName();
            if (resolvedName != null && !resolvedName.isBlank()) {
                cachedBotIdsByName.put(resolvedName.toLowerCase(Locale.ROOT), resolvedId);
            }
        }
        return situation;
    }

    private Player findOnlineBot(UUID uuid, String botName) {
        if (plugin != null && plugin.getFakePlayerManager() != null && botName != null && !botName.isBlank()) {
            Player entity = plugin.getFakePlayerManager().getOnlineBotEntity(botName);
            if (entity != null && entity.isOnline()) {
                return entity;
            }
        }
        Collection<Player> bots = onlineBotsSupplier.get();
        if (bots != null) {
            for (Player bot : bots) {
                if (bot == null) {
                    continue;
                }
                if (uuid != null && uuid.equals(bot.getUniqueId())) {
                    return bot;
                }
                if (botName != null && botName.equalsIgnoreCase(bot.getName())) {
                    return bot;
                }
            }
        }
        return null;
    }

    boolean handleBehaviorChat(Player bot, String rawMessage) {
        if (bot == null || rawMessage == null || rawMessage.isBlank() || !config.isAllowBehaviorChat()) {
            return false;
        }

        String trimmed = rawMessage.trim();
        if (config.isDelegateToChatEngine() && aiChatProcessor != null) {
            return aiChatProcessor.dispatchBehaviorChat(bot, trimmed);
        }

        String safeInitial = AiOutputSanitizer.sanitizeForPublicBotChat(trimmed);
        if (safeInitial == null || safeInitial.isBlank()) {
            return false;
        }

        if (languageService != null) {
            ServerContextTracker tracker = (plugin != null) ? plugin.getServerContextTracker() : null;
            String recentLang = (tracker != null && tracker.getSnapshot() != null)
                    ? tracker.getSnapshot().inferredLanguage()
                    : "";
            AiLanguageService.LanguageResolution resolution =
                    languageService.resolveTargetLanguageDetailed(null, recentLang);
            if (resolution != null && resolution.shouldForceTranslate()) {
                final String baseSafe = safeInitial;
                if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null) {
                    Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                        String translated = languageService.ensureTargetLanguage(baseSafe, resolution);
                        String candidate = (translated != null && !translated.isBlank())
                                ? AiOutputSanitizer.sanitizeForPublicBotChat(translated.trim())
                                : baseSafe;
                        if (candidate == null || candidate.isBlank()) {
                            return;
                        }
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (runtimeEnabled && started && bot.isOnline() && !isBotDeadSafe(bot)) {
                                executor.getWorldAdapter().sendChat(bot, candidate);
                            }
                        });
                    });
                    return true;
                }
                String translated = languageService.ensureTargetLanguage(baseSafe, resolution);
                if (translated != null && !translated.isBlank()) {
                    safeInitial = AiOutputSanitizer.sanitizeForPublicBotChat(translated.trim());
                }
                if (safeInitial == null || safeInitial.isBlank()) {
                    return false;
                }
            }
        }

        executor.getWorldAdapter().sendChat(bot, safeInitial);
        return true;
    }

    private void onBotDeathReset(UUID botId) {
        if (botId == null) {
            return;
        }
        clearCachedSituation(botId);
        dispatcher.removeBot(botId);
        executor.removeBot(botId);
        reflexMonitor.removeBot(botId);
        humanizer.removeBot(botId);
        planController.removeBot(botId);
    }

    public void onCollaboratorBlockPlace(BlockPlaceEvent event) {
        if (!runtimeEnabled || !started || event == null) {
            return;
        }
        Player player = event.getPlayer();
        Block block = event.getBlockPlaced();
        if (player == null || block == null || block.getWorld() == null) {
            return;
        }
        if (isActiveBotUuid(player.getUniqueId()) || isBotEntity(player)) {
            return;
        }
        String worldName = block.getWorld().getName();
        boolean matched = planController.onCollaboratorBlockPlaced(
                worldName,
                block.getX(),
                block.getY(),
                block.getZ(),
                block.getType(),
                player.getName()
        );
        if (matched) {
            AiDebugTracer.trace(AiDebugTracer.Category.PLAN, logger,
                    "Credited collaborator %s placing %s at (%d,%d,%d) in %s",
                    player.getName(), block.getType().name(),
                    block.getX(), block.getY(), block.getZ(), worldName);
        }
    }

    private boolean isBotEntity(Player player) {
        if (player == null) {
            return false;
        }
        if (isActiveBotUuid(player.getUniqueId()) || player.hasMetadata("NPC")) {
            return true;
        }
        if (plugin != null) {
            FozminespoofApi bridge = plugin.getBridge();
            if (bridge != null && player.getUniqueId() != null && bridge.isFakePlayer(player.getUniqueId())) {
                return true;
            }
            FakePlayerManager fpm = plugin.getFakePlayerManager();
            if (fpm != null && player.getName() != null && fpm.isBotOnline(player.getName())) {
                return true;
            }
        }
        return false;
    }

    final class CollaboratorBuildListener implements Listener {
        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onCollaboratorBlockPlace(BlockPlaceEvent event) {
            AiBehaviorManager.this.onCollaboratorBlockPlace(event);
        }
    }

    private static BotSurvivalLifecycleHandler.MortalModeController createBridgeMortalController(FozmineSpoofCore plugin) {
        return new BotSurvivalLifecycleHandler.MortalModeController() {
            @Override
            public void setMortalMode(UUID botId, boolean mortal) {
                FozminespoofApi bridge = (plugin != null) ? plugin.getBridge() : null;
                if (bridge != null && botId != null) {
                    bridge.setBotMortalMode(botId, mortal);
                }
            }

            @Override
            public boolean isMortalMode(UUID botId) {
                FozminespoofApi bridge = (plugin != null) ? plugin.getBridge() : null;
                return bridge != null && botId != null && bridge.isBotMortalMode(botId);
            }

            @Override
            public Player respawnBot(Player bot) {
                FozminespoofApi bridge = (plugin != null) ? plugin.getBridge() : null;
                if (bridge == null || bot == null || bot.getUniqueId() == null) {
                    return null;
                }
                if (!bridge.isFakePlayer(bot.getUniqueId())) {
                    return null;
                }
                Player respawned = bridge.respawnFakePlayer(bot.getUniqueId());
                if (respawned != null) {
                    FakePlayerManager fpm = plugin.getFakePlayerManager();
                    if (fpm != null && bot.getName() != null) {
                        fpm.updateOnlineBotEntity(bot.getName(), respawned);
                    }
                }
                return respawned;
            }
        };
    }

    private boolean saveProfileAtomically() {
        try {
            ServerBehaviorProfile profile = learner.getCurrentProfile();
            if (profile == null) {
                profile = ServerBehaviorProfile.coldStartDefault();
            }
            Path profilePath = config.resolveDataDirectory().resolve(PROFILE_FILE_NAME);
            profile.saveAtomically(profilePath);
            return true;
        } catch (IOException e) {
            logger.log(Level.WARNING, "[AiBehaviorManager] Failed to save server_profile.json: " + e.getMessage(), e);
            return false;
        }
    }

    private boolean isBotInActiveWorld(Player bot) {
        List<String> activeWorlds = config.getActiveWorlds();
        if (activeWorlds == null || activeWorlds.isEmpty()) {
            return true;
        }
        try {
            World world = bot.getWorld();
            if (world == null || world.getName() == null) {
                return false;
            }
            String worldName = world.getName();
            for (String allowed : activeWorlds) {
                if (allowed != null && allowed.equalsIgnoreCase(worldName)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    boolean isActiveBotUuid(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        Collection<Player> bots = onlineBotsSupplier.get();
        if (bots == null) {
            return false;
        }
        for (Player bot : bots) {
            if (bot != null && !isExcludedHelperBot(bot) && uuid.equals(bot.getUniqueId())) {
                return true;
            }
        }
        return false;
    }

    private static Collection<Player> collectOnlineBots(FakePlayerManager fakePlayerManager) {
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

    // --- Getters ---

    public AiBehaviorConfig getConfig() { return config; }
    public LocalBehaviorBank getBank() { return bank; }
    public PlayerBehaviorCollector getCollector() { return collector; }
    public ProfileLearnerService getLearner() { return learner; }
    public MultiBotAiDispatcher getDispatcher() { return dispatcher; }
    public BotActionExecutor getExecutor() { return executor; }
    public BotMotionHumanizer getHumanizer() { return humanizer; }
    public BotReflexMonitor getReflexMonitor() { return reflexMonitor; }
    public AiApiClient getApiClient() { return apiClient; }
    public BotWorldDistributor getWorldDistributor() { return worldDistributor; }
    public StaggeredWorldPlacementQueue getPlacementQueue() { return placementQueue; }
    public BotSurvivalLifecycleHandler getSurvivalLifecycleHandler() { return survivalLifecycleHandler; }
    public BotPlanController getPlanController() { return planController; }
    public BotEquipmentManager getEquipmentManager() { return executor.getEquipmentManager(); }
}
