package org.phantam.fozminespoofcore.ai.world;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.perception.BotPerceptionService;
import org.phantam.fozminespoofcore.utils.Range;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Manages bot survival-mode transitions, mortal-mode bridge state, death cleanup,
 * and delayed auto-respawn into safe loaded chunks.
 * Never grants starter kits or spawns items.
 */
public class BotSurvivalLifecycleHandler implements Listener {

    /**
     * Decoupled bridge contract for toggling bot mortality without coupling to NMS modules.
     */
    public interface MortalModeController {

        void setMortalMode(UUID botId, boolean mortal);

        default boolean isMortalMode(UUID botId) {
            return false;
        }

        /**
         * Respawns {@code bot} cleanly while preserving fake-player entity registration and mortality.
         * Returns the live replacement {@link Player}, or {@code null} to fall back to {@code spigot().respawn()}.
         */
        default Player respawnBot(Player bot) {
            return null;
        }
    }

    /**
     * Injectable delayed-task scheduler hook for deterministic unit testing.
     */
    @FunctionalInterface
    public interface RespawnScheduler {
        void scheduleLater(long delayTicks, Runnable task);
    }

    private final AiBehaviorConfig config;
    private final BotWorldDistributor worldDistributor;
    private final MortalModeController mortalModeController;
    private final Predicate<UUID> isBot;
    private final Logger logger;
    private final RespawnScheduler respawnScheduler;
    private final Consumer<UUID> clearMovementCallback;

    private final Set<UUID> survivalInitializedBots = ConcurrentHashMap.newKeySet();
    private final Set<UUID> pendingRespawns = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Long> pendingRespawnTokens = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, BukkitTask> pendingRespawnTasks = new ConcurrentHashMap<>();
    private final AtomicLong respawnTokenGen = new AtomicLong(0L);
    private final Plugin plugin;
    private volatile Consumer<Player> respawnCallback;

    public BotSurvivalLifecycleHandler(AiBehaviorConfig config,
                                       BotWorldDistributor worldDistributor,
                                       MortalModeController mortalModeController,
                                       Predicate<UUID> isBot,
                                       Plugin plugin,
                                       Logger logger) {
        this(config, worldDistributor, mortalModeController, isBot, plugin, null, logger);
    }

    public BotSurvivalLifecycleHandler(AiBehaviorConfig config,
                                       BotWorldDistributor worldDistributor,
                                       MortalModeController mortalModeController,
                                       Predicate<UUID> isBot,
                                       Plugin plugin,
                                       Consumer<UUID> clearMovementCallback,
                                       Logger logger) {
        this(config, worldDistributor, mortalModeController, isBot,
                defaultScheduler(plugin), clearMovementCallback, logger, plugin);
    }

    public BotSurvivalLifecycleHandler(AiBehaviorConfig config,
                                       BotWorldDistributor worldDistributor,
                                       MortalModeController mortalModeController,
                                       Predicate<UUID> isBot,
                                       RespawnScheduler respawnScheduler,
                                       Consumer<UUID> clearMovementCallback,
                                       Logger logger) {
        this(config, worldDistributor, mortalModeController, isBot,
                respawnScheduler, clearMovementCallback, logger, null);
    }

    private BotSurvivalLifecycleHandler(AiBehaviorConfig config,
                                        BotWorldDistributor worldDistributor,
                                        MortalModeController mortalModeController,
                                        Predicate<UUID> isBot,
                                        RespawnScheduler respawnScheduler,
                                        Consumer<UUID> clearMovementCallback,
                                        Logger logger,
                                        Plugin plugin) {
        this.config = Objects.requireNonNull(config, "config");
        this.worldDistributor = Objects.requireNonNull(worldDistributor, "worldDistributor");
        this.mortalModeController = mortalModeController != null ? mortalModeController : (id, mortal) -> {};
        this.isBot = isBot != null ? isBot : uuid -> false;
        this.logger = logger != null ? logger : Logger.getLogger(BotSurvivalLifecycleHandler.class.getName());
        this.respawnScheduler = respawnScheduler != null ? respawnScheduler : defaultScheduler(null);
        this.clearMovementCallback = clearMovementCallback;
        this.plugin = plugin;

        this.worldDistributor.setRestoreGodModeCallback(this::restoreGodMode);
    }

    public void setRespawnCallback(Consumer<Player> respawnCallback) {
        this.respawnCallback = respawnCallback;
    }

    /**
     * Applies survival mode and mortality flags to {@code bot} according to {@code ai-config.yml}.
     * Restores full health and food when freshly entering survival mode or when health <= 0.
     * Never modifies inventory or gives starter items.
     */
    public void applySurvivalMode(Player bot) {
        if (bot == null || bot.getUniqueId() == null) {
            return;
        }
        UUID botId = bot.getUniqueId();
        boolean godMode = config.isGodMode();
        boolean mortal = !godMode;

        mortalModeController.setMortalMode(botId, mortal);
        bot.setInvulnerable(godMode);
        bot.setGameMode(GameMode.SURVIVAL);

        boolean freshlyTransitioned = survivalInitializedBots.add(botId);
        double currentHealth = safeGetHealth(bot);
        if (freshlyTransitioned || currentHealth <= 0.0) {
            double maxHealth = BotPerceptionService.resolveMaxHealth(bot);
            try {
                bot.setHealth(maxHealth);
            } catch (Throwable ignored) {
            }
            try {
                bot.setFoodLevel(20);
                bot.setSaturation(5.0f);
            } catch (Throwable ignored) {
            }
        }

        AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                "Applied survival mode for bot %s (mortal=%s, godMode=%s, freshTransition=%s).",
                botId, mortal, godMode, freshlyTransitioned);
    }

    /**
     * Restores legacy god-mode invulnerability when AI survival behavior is disabled or bot returns to {@code botworld}.
     */
    public void restoreGodMode(Player bot) {
        if (bot == null || bot.getUniqueId() == null) {
            return;
        }
        UUID botId = bot.getUniqueId();
        mortalModeController.setMortalMode(botId, false);
        bot.setInvulnerable(true);
        survivalInitializedBots.remove(botId);
        cancelPendingRespawn(botId);

        AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                "Restored god-mode for bot %s (mortal=false, invulnerable=true).", botId);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBotFoodLevelChange(FoodLevelChangeEvent event) {
        if (event == null || !(event.getEntity() instanceof Player bot) || bot.getUniqueId() == null) {
            return;
        }
        if (!isBot.test(bot.getUniqueId())) {
            return;
        }
        if (config.isGodMode() || !config.isEnableHunger()) {
            event.setCancelled(true);
            event.setFoodLevel(20);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBotDeath(PlayerDeathEvent event) {
        if (event == null) {
            return;
        }
        Player victim = event.getEntity();
        if (victim == null || victim.getUniqueId() == null) {
            return;
        }
        UUID botId = victim.getUniqueId();
        if (!isBot.test(botId)) {
            return;
        }
        if (config.isGodMode()) {
            return;
        }

        if (clearMovementCallback != null) {
            try {
                clearMovementCallback.accept(botId);
            } catch (Throwable t) {
                logger.log(Level.WARNING, "[AI-WORLD] Failed clearing movement state on death for " + botId + ": " + t.getMessage(), t);
            }
        }

        if (!config.isAutoRespawnOnDeath()) {
            return;
        }

        if (!pendingRespawns.add(botId)) {
            return;
        }

        long token = respawnTokenGen.incrementAndGet();
        pendingRespawnTokens.put(botId, token);
        long delayTicks = Range.parse(config.getRespawnDelaySeconds(), 4.0, 9.0).getRandomTicks();
        AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                "Bot %s died in survival mode; scheduling auto-respawn in %d ticks.", botId, delayTicks);

        Runnable task = () -> executeDelayedRespawn(victim, token);
        if (plugin != null && Bukkit.getServer() != null) {
            try {
                if (plugin.isEnabled()) {
                    BukkitTask scheduled = Bukkit.getScheduler().runTaskLater(plugin, task, Math.max(1L, delayTicks));
                    pendingRespawnTasks.put(botId, scheduled);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        respawnScheduler.scheduleLater(delayTicks, task);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBotQuit(PlayerQuitEvent event) {
        if (event != null && event.getPlayer() != null && event.getPlayer().getUniqueId() != null) {
            onBotDespawn(event.getPlayer().getUniqueId());
        }
    }

    public void onBotDespawn(UUID botId) {
        if (botId == null) {
            return;
        }
        survivalInitializedBots.remove(botId);
        cancelPendingRespawn(botId);
        worldDistributor.onBotDespawn(botId);
    }

    /**
     * Cancels all pending respawn tasks and clears per-bot lifecycle tracking (e.g. on disable/reload).
     */
    public void clear() {
        for (BukkitTask task : pendingRespawnTasks.values()) {
            if (task != null) {
                try {
                    task.cancel();
                } catch (Throwable ignored) {
                }
            }
        }
        pendingRespawnTasks.clear();
        pendingRespawns.clear();
        pendingRespawnTokens.clear();
        survivalInitializedBots.clear();
    }

    private void cancelPendingRespawn(UUID botId) {
        if (botId == null) {
            return;
        }
        pendingRespawns.remove(botId);
        pendingRespawnTokens.remove(botId);
        BukkitTask task = pendingRespawnTasks.remove(botId);
        if (task != null) {
            try {
                task.cancel();
            } catch (Throwable ignored) {
            }
        }
    }

    public boolean isRespawnPending(UUID botId) {
        return botId != null && pendingRespawns.contains(botId);
    }

    public boolean isSurvivalInitialized(UUID botId) {
        return botId != null && survivalInitializedBots.contains(botId);
    }

    private void executeDelayedRespawn(Player victim, long token) {
        if (victim == null || victim.getUniqueId() == null) {
            return;
        }
        UUID botId = victim.getUniqueId();
        pendingRespawnTasks.remove(botId);
        if (!pendingRespawns.remove(botId)
                || !pendingRespawnTokens.remove(botId, token)
                || !config.isEnabled()
                || config.isGodMode()
                || !isBot.test(botId)) {
            return;
        }

        if (!isBotOnline(victim)) {
            AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                    "Skipped delayed respawn for offline bot %s.", botId);
            return;
        }

        Player liveVictim = performRespawnReset(victim);
        survivalInitializedBots.remove(botId);
        applySurvivalMode(liveVictim);
        boolean queued = worldDistributor.enqueueBotPlacement(liveVictim);

        Consumer<Player> callback = this.respawnCallback;
        if (callback != null) {
            try {
                callback.accept(liveVictim);
            } catch (Throwable t) {
                logger.log(Level.WARNING, "[AI-WORLD] Respawn callback failed for " + botId + ": " + t.getMessage(), t);
            }
        }

        AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                "Executed delayed respawn for bot %s (queuedPlacement=%s).", botId, queued);
    }

    private Player performRespawnReset(Player victim) {
        Player resolved = victim;
        try {
            Player bridgeRespawned = mortalModeController.respawnBot(victim);
            if (bridgeRespawned != null) {
                resolved = bridgeRespawned;
            } else {
                Player.Spigot spigot = victim.spigot();
                if (spigot != null) {
                    spigot.respawn();
                }
            }
        } catch (Throwable ignored) {
            // Fallback for mock/unit-test environments or when entity is already alive
        }

        try {
            resolved.setFireTicks(0);
            resolved.setFallDistance(0.0f);
        } catch (Throwable ignored) {
        }
        return resolved;
    }

    private static RespawnScheduler defaultScheduler(Plugin plugin) {
        return (delayTicks, task) -> {
            if (task == null) {
                return;
            }
            long safeDelay = Math.max(1L, delayTicks);
            if (plugin != null) {
                try {
                    Bukkit.getScheduler().runTaskLater(plugin, task, safeDelay);
                    return;
                } catch (Throwable ignored) {
                }
            }
            task.run();
        };
    }

    private static boolean isBotOnline(Player bot) {
        try {
            return bot.isOnline();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static double safeGetHealth(Player bot) {
        try {
            return bot.getHealth();
        } catch (Throwable ignored) {
            return 20.0;
        }
    }
}
