package org.phantam.fozminespoofcore.ai;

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
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.client.AiApiClient;
import org.phantam.fozminespoofcore.ai.client.MultiBotAiDispatcher;
import org.phantam.fozminespoofcore.ai.client.ProfileLearnerService;
import org.phantam.fozminespoofcore.ai.collector.LocalBehaviorBank;
import org.phantam.fozminespoofcore.ai.collector.PlayerBehaviorCollector;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.executor.BotReflexMonitor;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Top-level lifecycle coordinator for the AI behavior &amp; human-motion engine.
 * Wires configuration, behavior bank, passive collector, profile learner, multi-bot dispatcher,
 * motion humanizer, tick executor, and reflex monitor.
 */
public class AiBehaviorManager {

    private static final String PROFILE_FILE_NAME = "server_profile.json";
    private static final double CONTEXT_ENTITY_SCAN_RADIUS = 16.0;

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
    private final Supplier<Collection<Player>> onlineBotsSupplier;

    private volatile boolean runtimeEnabled;
    private volatile boolean started = false;
    private volatile boolean reflexListenerRegistered = false;
    private volatile BukkitTask tickTask;

    public AiBehaviorManager(FozmineSpoofCore plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.logger = plugin.getLogger();
        this.config = new AiBehaviorConfig(plugin, plugin.getAiConfig());
        this.bank = new LocalBehaviorBank(this.config, this.logger);
        this.collector = new PlayerBehaviorCollector(plugin, this.config, this.bank);
        this.apiClient = new AiApiClient(this.config, this.logger);
        this.learner = new ProfileLearnerService(this.config, this.bank, this.apiClient, this.logger);
        this.humanizer = new BotMotionHumanizer(this.config, this.bank, this.learner);
        this.executor = new BotActionExecutor(this.config, plugin.getConfigManager(), this.humanizer);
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
                this::isActiveBotUuid
        );
        this.onlineBotsSupplier = () -> collectOnlineBots(plugin.getFakePlayerManager());
        this.runtimeEnabled = this.config.isEnabled();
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
        this.runtimeEnabled = config.isEnabled();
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
            if (!reflexListenerRegistered) {
                Bukkit.getPluginManager().registerEvents(reflexMonitor, plugin);
                reflexListenerRegistered = true;
            }
            long reflexInterval = Math.max(1L, config.getReflexIntervalTicks());
            tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickActiveBots, 1L, reflexInterval);
        }

        started = true;
        DebugLogger.log(logger, "AiBehaviorManager: started (provider=%s, bankClips=%d)",
                config.getEffectiveProvider(), bank.size());
    }

    /**
     * Reloads {@code ai-behavior.yml} and synchronizes runtime tasks and listeners accordingly.
     */
    public synchronized void reload() {
        config.reload();
        boolean nextEnabled = config.isEnabled();
        stopRuntimeSubsystems();
        runtimeEnabled = nextEnabled;
        if (nextEnabled) {
            start();
        }
    }

    /**
     * Updates runtime activation (for {@code /spoof ai toggle}) without modifying {@code ai-behavior.yml} on disk.
     */
    public synchronized void setRuntimeEnabled(boolean enabled) {
        this.runtimeEnabled = enabled;
        config.setEnabled(enabled);
        if (enabled) {
            if (!started) {
                start();
            }
        } else {
            stopRuntimeSubsystems();
        }
    }

    public boolean isRuntimeEnabled() {
        return runtimeEnabled;
    }

    public boolean isStarted() {
        return started;
    }

    /**
     * Gracefully stops all tasks, unregisters listeners, flushes behavior data atomically,
     * and shuts down the HTTP client.
     */
    public synchronized void shutdown() {
        runtimeEnabled = false;
        stopTickTaskAndReflexListener();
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

        try {
            apiClient.shutdown();
        } catch (Exception e) {
            logger.log(Level.WARNING, "[AiBehaviorManager] Error shutting down AI API client: " + e.getMessage(), e);
        }
    }

    /**
     * Cleans up per-bot runtime state when a fake player despawns or quits.
     */
    public void onBotDespawn(UUID botId) {
        if (botId == null) {
            return;
        }
        dispatcher.removeBot(botId);
        executor.removeBot(botId);
        reflexMonitor.removeBot(botId);
        humanizer.removeBot(botId);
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
        List<Player> activeBots = new ArrayList<>(onlineBots.size());
        for (Player bot : onlineBots) {
            if (bot != null && isBotInActiveWorld(bot)) {
                activeBots.add(bot);
            }
        }
        if (activeBots.isEmpty()) {
            return;
        }
        reflexMonitor.evaluateAll(activeBots);
        executor.tickAll(activeBots);
    }

    /**
     * Computes a live normalized {@link ContextVector} snapshot for diagnostics/inspection commands.
     */
    public ContextVector buildBotContext(Player bot) {
        if (bot == null) {
            return new ContextVector(1.0, 1.0, 1.0, 0.0, 0.0, 0.0);
        }
        double health = 20.0;
        double maxHealth = 20.0;
        int food = 20;
        try {
            health = bot.getHealth();
            AttributeInstance maxAttr = bot.getAttribute(Attribute.GENERIC_MAX_HEALTH);
            if (maxAttr != null && maxAttr.getValue() > 0.0) {
                maxHealth = maxAttr.getValue();
            }
            food = bot.getFoodLevel();
        } catch (Throwable ignored) {
        }

        double nearestDist = CONTEXT_ENTITY_SCAN_RADIUS;
        double nearestType = 0.0;
        boolean frontBlocked = false;
        Material heldMaterial = Material.AIR;

        try {
            Location loc = bot.getLocation();
            if (loc != null && loc.getWorld() != null) {
                Vector dir = loc.getDirection();
                if (dir != null) {
                    Vector horiz = dir.clone().setY(0);
                    if (horiz.lengthSquared() > 1e-6) {
                        horiz.normalize();
                        Location ahead = loc.clone().add(horiz);
                        Block feet = ahead.getBlock();
                        Block head = ahead.clone().add(0, 1, 0).getBlock();
                        frontBlocked = (feet != null && feet.getType().isSolid())
                                || (head != null && head.getType().isSolid());
                    }
                }

                List<Entity> nearby = bot.getNearbyEntities(CONTEXT_ENTITY_SCAN_RADIUS, 8.0, CONTEXT_ENTITY_SCAN_RADIUS);
                double bestDistSq = CONTEXT_ENTITY_SCAN_RADIUS * CONTEXT_ENTITY_SCAN_RADIUS;
                Entity closest = null;
                for (Entity entity : nearby) {
                    if (entity == null || entity.equals(bot) || !(entity instanceof LivingEntity)) {
                        continue;
                    }
                    double dSq = loc.distanceSquared(entity.getLocation());
                    if (dSq < bestDistSq) {
                        bestDistSq = dSq;
                        closest = entity;
                    }
                }
                if (closest != null) {
                    nearestDist = Math.sqrt(bestDistSq);
                    nearestType = PlayerBehaviorCollector.classifyEntityType(closest);
                }
            }
            EntityEquipment equipment = bot.getEquipment();
            ItemStack mainHand = equipment != null ? equipment.getItemInMainHand() : null;
            if (mainHand != null) {
                heldMaterial = mainHand.getType();
            }
        } catch (Throwable ignored) {
        }

        return PlayerBehaviorCollector.buildContextVector(
                health,
                maxHealth,
                food,
                nearestDist,
                CONTEXT_ENTITY_SCAN_RADIUS,
                nearestType,
                frontBlocked,
                heldMaterial
        );
    }

    public List<Player> getOnlineActiveBots() {
        Collection<Player> bots = onlineBotsSupplier.get();
        if (bots == null || bots.isEmpty()) {
            return List.of();
        }
        List<Player> result = new ArrayList<>(bots.size());
        for (Player bot : bots) {
            if (bot != null) {
                result.add(bot);
            }
        }
        return List.copyOf(result);
    }

    private void stopRuntimeSubsystems() {
        stopTickTaskAndReflexListener();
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
    }

    private void stopTickTaskAndReflexListener() {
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

    private boolean isActiveBotUuid(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        Collection<Player> bots = onlineBotsSupplier.get();
        if (bots == null) {
            return false;
        }
        for (Player bot : bots) {
            if (bot != null && uuid.equals(bot.getUniqueId())) {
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
}
