package org.phantam.fozminespoofcore.manager;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.utils.BotNameProvider;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * High-performance, adaptive Bot Lifecycle Manager.
 * Manages bot session lifetimes, staggered joins/quits, and target population scaling.
 */
public class BotLifecycleManager {

    private record BotSession(String canonicalName, long expireAt) {}

    private final FozmineSpoofCore plugin;
    private final FakePlayerManager manager;
    private final ConfigManager config;

    private final Map<String, BotSession> botExpirationTimes = new ConcurrentHashMap<>();
    private final Map<String, Long> despawnCooldowns = new ConcurrentHashMap<>();
    private final Set<String> spawning = ConcurrentHashMap.newKeySet();

    private final Queue<String> despawnQueue = new ConcurrentLinkedQueue<>();
    private final Set<String> pendingDespawnSet = ConcurrentHashMap.newKeySet();
    private final Set<BukkitTask> pendingSpawnTasks = ConcurrentHashMap.newKeySet();
    private final AtomicInteger pendingDelayedSpawns = new AtomicInteger(0);

    private BukkitRunnable lifecycleCheckTask;
    private BukkitRunnable maintenanceCheckTask;
    private BukkitRunnable despawnQueueTask;

    public BotLifecycleManager(FozmineSpoofCore plugin, FakePlayerManager manager, ConfigManager config) {
        this.plugin = plugin;
        this.manager = manager;
        this.config = config;

        startLifecycleCheck();
        startMaintenanceCheck();
        startDespawnQueueProcessor();
    }

    public void reload() {
        cancelPendingSpawnTasks();
        startLifecycleCheck();
        startMaintenanceCheck();
        startDespawnQueueProcessor();
        DebugLogger.log(plugin.getLogger(), "BotLifecycleManager: adaptive scheduler reloaded.");
    }

    /**
     * Cancels all recurring and delayed lifecycle tasks and clears transient tracking state.
     */
    public void shutdown() {
        if (lifecycleCheckTask != null) {
            lifecycleCheckTask.cancel();
            lifecycleCheckTask = null;
        }
        if (maintenanceCheckTask != null) {
            maintenanceCheckTask.cancel();
            maintenanceCheckTask = null;
        }
        if (despawnQueueTask != null) {
            despawnQueueTask.cancel();
            despawnQueueTask = null;
        }
        cancelPendingSpawnTasks();
        despawnQueue.clear();
        pendingDespawnSet.clear();
        spawning.clear();
        botExpirationTimes.clear();
        despawnCooldowns.clear();
    }

    private void cancelPendingSpawnTasks() {
        for (BukkitTask task : new ArrayList<>(pendingSpawnTasks)) {
            try {
                task.cancel();
            } catch (Exception ignored) {
            }
        }
        pendingSpawnTasks.clear();
        pendingDelayedSpawns.set(0);
    }

    /**
     * Checks whether the given bot name belongs to the dedicated AI Helper Bot,
     * which is managed exclusively by {@link AiHelperBotManager}.
     */
    private boolean isAiHelperBot(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        AiHelperBotManager helperManager = plugin.getAiHelperBotManager();
        if (helperManager != null) {
            String activeHelper = helperManager.getHelperBotName();
            if (activeHelper != null && !activeHelper.isBlank() && name.equalsIgnoreCase(activeHelper)) {
                return true;
            }
        }
        AiConfig aiConfig = plugin.getAiConfig();
        if (aiConfig != null && aiConfig.isAiHelpEnabled()) {
            String configuredHelper = aiConfig.getAiHelpBotName();
            if (configuredHelper != null && !configuredHelper.isBlank() && name.equalsIgnoreCase(configuredHelper)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Assigns an individual session lifetime when a managed bot spawns.
     */
    public void onBotSpawn(String name) {
        if (name == null || name.isBlank()) return;
        String lowerName = name.toLowerCase(Locale.ROOT);

        spawning.remove(lowerName);
        despawnCooldowns.remove(lowerName);

        if (isAiHelperBot(name)) {
            botExpirationTimes.remove(lowerName);
            return;
        }

        long sessionLifetime = config.getLifetimeIntervalMillis();
        botExpirationTimes.put(lowerName, new BotSession(name, System.currentTimeMillis() + sessionLifetime));

        DebugLogger.log(plugin.getLogger(), "BotLifecycleManager: %s spawned (Session lifetime: %.1fs).",
                name, sessionLifetime / 1000.0);
    }

    /**
     * Handles bot despawn cleanup and assigns an adaptive rejoin cooldown.
     */
    public void onBotDespawn(String name) {
        if (name == null || name.isBlank()) return;
        String lowerName = name.toLowerCase(Locale.ROOT);

        botExpirationTimes.remove(lowerName);
        spawning.remove(lowerName);
        pendingDespawnSet.remove(lowerName);

        if (isAiHelperBot(name)) {
            return;
        }

        long adaptiveCooldown = Math.max(5000L, config.getLifetimeIntervalMillis() / 2);
        despawnCooldowns.put(lowerName, System.currentTimeMillis() + adaptiveCooldown);

        if (plugin.isEnabled()) {
            long delayTicks = Math.max(1L, config.getJoinQuitIntervalTicks());
            Bukkit.getScheduler().runTaskLater(plugin, this::maintainBotCount, delayTicks);
        }
    }

    public void initializeAndSpawn() {
        manager.loadCacheFromDatabaseAsync(true, this::addAllBotsToDatabaseAsync);
    }

    private void addAllBotsToDatabaseAsync() {
        if (!plugin.isEnabled()) return;

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                if (!plugin.isEnabled()) return;

                String worldName = config.getBotWorldName();
                Set<String> existingNames = manager.getAllDatabaseBots().stream()
                        .map(FakePlayerData::getName)
                        .filter(Objects::nonNull)
                        .map(n -> n.toLowerCase(Locale.ROOT))
                        .collect(Collectors.toSet());

                List<FakePlayerData> toAdd = new ArrayList<>();

                for (String name : BotNameProvider.getMinecraftNames()) {
                    if (!plugin.isEnabled()) return;

                    if (!existingNames.contains(name.toLowerCase(Locale.ROOT))) {
                        UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
                        FakePlayerData data = new FakePlayerData.Builder()
                                .name(name)
                                .uuid(uuid)
                                .world(worldName)
                                .location(0, 64, 0, 0, 0)
                                .active(false)
                                .build();
                        toAdd.add(data);
                        manager.updateCache(data);
                    }
                }

                if (!toAdd.isEmpty() && plugin.isEnabled()) {
                    plugin.getFakePlayerDatabase().saveFakePlayers(toAdd);
                    DebugLogger.log(plugin.getLogger(),
                            "BotLifecycleManager: pre-populated %d bots into database.", toAdd.size());
                }

                if (plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        if (!plugin.isEnabled()) return;
                        if (plugin.getAiHelperBotManager() != null) {
                            plugin.getAiHelperBotManager().updateHelperBot();
                        }
                        spawnInitialBotsInternal();
                    });
                }
            } catch (Exception e) {
                plugin.getLogger().severe("[BotLifecycleManager] Error pre-populating database: " + e.getMessage());
                e.printStackTrace();
            }
        });
    }

    private void spawnInitialBotsInternal() {
        if (!plugin.isEnabled()) return;
        int initial = config.getEffectiveBaseAmount();
        if (initial <= 0) return;

        DebugLogger.log(plugin.getLogger(), "BotLifecycleManager: Queuing %d initial bots...", initial);
        scheduleStaggeredSpawns(initial);
    }

    private void scheduleStaggeredSpawns(int count) {
        if (!plugin.isEnabled() || count <= 0) return;

        int maxSlots = Math.max(0, Bukkit.getMaxPlayers() - Bukkit.getOnlinePlayers().size());
        int toSchedule = Math.min(count, maxSlots);
        if (toSchedule <= 0) return;

        long accumDelay = 0L;
        for (int i = 0; i < toSchedule; i++) {
            long delay = accumDelay;
            pendingDelayedSpawns.incrementAndGet();

            final BukkitTask[] holder = new BukkitTask[1];
            holder[0] = Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (holder[0] != null) {
                    pendingSpawnTasks.remove(holder[0]);
                }
                pendingDelayedSpawns.updateAndGet(v -> Math.max(0, v - 1));

                if (!plugin.isEnabled()) return;
                if (Bukkit.getOnlinePlayers().size() >= Bukkit.getMaxPlayers()) return;

                int realPlayers = getRealPlayersCount();
                int target = config.getEffectiveBaseAmount() + (int) (realPlayers * config.getEffectivePercentRate() / 100.0);
                int currentEffectiveBots = calculateEffectiveBotCount();

                if (currentEffectiveBots < target) {
                    spawnOneBot();
                }
            }, delay);
            pendingSpawnTasks.add(holder[0]);

            accumDelay += Math.max(1L, config.getJoinQuitIntervalTicks());
        }
    }

    private void startLifecycleCheck() {
        if (lifecycleCheckTask != null) {
            lifecycleCheckTask.cancel();
        }

        long checkTicks = Math.max(10L, Math.min(60L, config.getLifetimeIntervalMillis() / 1000L * 2L));

        lifecycleCheckTask = new BukkitRunnable() {
            @Override
            public void run() {
                if (!plugin.isEnabled()) {
                    cancel();
                    return;
                }
                checkExpiredBots();
                cleanCooldowns();
            }
        };
        lifecycleCheckTask.runTaskTimer(plugin, checkTicks, checkTicks);
    }

    private void checkExpiredBots() {
        if (botExpirationTimes.isEmpty()) return;

        long now = System.currentTimeMillis();
        for (Map.Entry<String, BotSession> entry : new ArrayList<>(botExpirationTimes.entrySet())) {
            BotSession session = entry.getValue();
            if (session == null) continue;

            if (isAiHelperBot(session.canonicalName())) {
                botExpirationTimes.remove(entry.getKey());
                continue;
            }

            if (now >= session.expireAt()) {
                DebugLogger.log(plugin.getLogger(), "BotLifecycleManager: bot '%s' reached session end, queuing despawn.",
                        session.canonicalName());
                queueDespawn(session.canonicalName());
            }
        }
    }

    private void cleanCooldowns() {
        if (despawnCooldowns.isEmpty()) return;
        long now = System.currentTimeMillis();
        despawnCooldowns.entrySet().removeIf(entry -> now >= entry.getValue());
    }

    private void startMaintenanceCheck() {
        if (maintenanceCheckTask != null) {
            maintenanceCheckTask.cancel();
        }

        long checkInterval = Math.max(20L, config.getJoinQuitIntervalTicks() * 4L);

        maintenanceCheckTask = new BukkitRunnable() {
            @Override
            public void run() {
                if (!plugin.isEnabled()) {
                    cancel();
                    return;
                }
                maintainBotCount();
            }
        };
        maintenanceCheckTask.runTaskTimer(plugin, checkInterval, checkInterval);
    }

    private int getRealPlayersCount() {
        int realPlayers = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player != null && !manager.isBotOnline(player.getName())) {
                realPlayers++;
            }
        }
        return realPlayers;
    }

    private int getOnlineManagedBotCount() {
        int count = 0;
        for (FakePlayerData bot : manager.getOnlineBotsData()) {
            if (bot != null && bot.getName() != null && !isAiHelperBot(bot.getName())) {
                count++;
            }
        }
        return count;
    }

    /**
     * Computes effective managed bot count without double-counting.
     */
    private int calculateEffectiveBotCount() {
        int onlineCount = getOnlineManagedBotCount();
        return onlineCount + spawning.size() + pendingDelayedSpawns.get() - pendingDespawnSet.size();
    }

    private void maintainBotCount() {
        if (!plugin.isEnabled()) return;

        int realPlayers = getRealPlayersCount();
        int effectiveBotCount = calculateEffectiveBotCount();
        int onlineCount = getOnlineManagedBotCount();

        int target = config.getEffectiveBaseAmount() + (int) (realPlayers * config.getEffectivePercentRate() / 100.0);

        DebugLogger.logFine(plugin.getLogger(),
                "BotLifecycleManager: maintainBotCount -> Effective=%d (Online=%d, Spawning=%d, PendingSpawn=%d, PendingDespawn=%d) | Target=%d",
                effectiveBotCount, onlineCount, spawning.size(), pendingDelayedSpawns.get(), pendingDespawnSet.size(), target);

        if (effectiveBotCount < target) {
            int needed = target - effectiveBotCount;
            if (needed == 1) {
                spawnOneBot();
            } else {
                scheduleStaggeredSpawns(needed);
            }
        } else if (onlineCount > target && pendingDespawnSet.isEmpty()) {
            queueExcessBotsForDespawn(onlineCount - target);
        }
    }

    private void queueExcessBotsForDespawn(int excessCount) {
        Collection<FakePlayerData> onlineBots = manager.getOnlineBotsData();
        if (onlineBots == null || onlineBots.isEmpty()) return;

        int count = 0;
        for (FakePlayerData bot : onlineBots) {
            if (count >= excessCount) break;
            if (bot != null && bot.getName() != null && !isAiHelperBot(bot.getName())) {
                queueDespawn(bot.getName());
                count++;
            }
        }
    }

    private void queueDespawn(String name) {
        if (name == null || name.isBlank() || isAiHelperBot(name)) return;
        String lowerName = name.toLowerCase(Locale.ROOT);

        FakePlayerData data = manager.getBotData(name);
        String canonicalName = (data != null && data.getName() != null) ? data.getName() : name;

        if (pendingDespawnSet.add(lowerName)) {
            despawnQueue.add(canonicalName);
        }
    }

    private void startDespawnQueueProcessor() {
        if (despawnQueueTask != null) {
            despawnQueueTask.cancel();
        }

        long intervalTicks = Math.max(1L, config.getJoinQuitIntervalTicks());

        despawnQueueTask = new BukkitRunnable() {
            @Override
            public void run() {
                if (!plugin.isEnabled()) {
                    cancel();
                    return;
                }
                if (despawnQueue.isEmpty()) return;

                String canonicalName = despawnQueue.poll();
                if (canonicalName != null) {
                    String lowerKey = canonicalName.toLowerCase(Locale.ROOT);
                    DebugLogger.log(plugin.getLogger(), "BotLifecycleManager: executing sequential quit for bot '%s'", canonicalName);
                    boolean despawned = manager.despawnBot(canonicalName);
                    if (!despawned) {
                        // Ensure pending sets never leak if the bot was already removed/despawned
                        pendingDespawnSet.remove(lowerKey);
                        botExpirationTimes.remove(lowerKey);
                    }
                }
            }
        };
        despawnQueueTask.runTaskTimer(plugin, intervalTicks, intervalTicks);
    }

    /**
     * Spawns a single managed bot using adaptive cooldown fallback while respecting server capacity.
     */
    public void spawnOneBot() {
        if (!plugin.isEnabled()) return;
        if (Bukkit.getOnlinePlayers().size() >= Bukkit.getMaxPlayers()) {
            DebugLogger.logFine(plugin.getLogger(), "BotLifecycleManager: server is at max capacity, skipping spawn.");
            return;
        }

        Collection<FakePlayerData> allBots = manager.getAllDatabaseBots();
        long now = System.currentTimeMillis();

        List<FakePlayerData> availableOfflineBots = allBots.stream()
                .filter(d -> d != null && d.getName() != null)
                .filter(d -> !isAiHelperBot(d.getName()))
                .filter(d -> !manager.isBotOnline(d.getName()))
                .filter(d -> !spawning.contains(d.getName().toLowerCase(Locale.ROOT)))
                .filter(d -> !pendingDespawnSet.contains(d.getName().toLowerCase(Locale.ROOT)))
                .filter(d -> {
                    Long coolUntil = despawnCooldowns.get(d.getName().toLowerCase(Locale.ROOT));
                    return coolUntil == null || now >= coolUntil;
                })
                .collect(Collectors.toList());

        if (availableOfflineBots.isEmpty()) {
            availableOfflineBots = allBots.stream()
                    .filter(d -> d != null && d.getName() != null)
                    .filter(d -> !isAiHelperBot(d.getName()))
                    .filter(d -> !manager.isBotOnline(d.getName()))
                    .filter(d -> !spawning.contains(d.getName().toLowerCase(Locale.ROOT)))
                    .filter(d -> !pendingDespawnSet.contains(d.getName().toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        }

        if (!availableOfflineBots.isEmpty()) {
            Collections.shuffle(availableOfflineBots);
            final String name = availableOfflineBots.get(0).getName();
            final String lowerKey = name.toLowerCase(Locale.ROOT);

            if (spawning.add(lowerKey)) {
                manager.spawnBotAsync(name, success -> {
                    if (!Boolean.TRUE.equals(success)) {
                        spawning.remove(lowerKey);
                        DebugLogger.log(plugin.getLogger(), "BotLifecycleManager: failed to spawn inactive bot '%s'", name);
                    }
                });
            }
            return;
        }

        Set<String> usedNamesLower = new HashSet<>();
        for (FakePlayerData d : allBots) {
            if (d != null && d.getName() != null) {
                usedNamesLower.add(d.getName().toLowerCase(Locale.ROOT));
            }
        }
        usedNamesLower.addAll(spawning);

        final String newName = BotNameProvider.getNextAvailableName(usedNamesLower);
        final String newLowerKey = newName.toLowerCase(Locale.ROOT);

        if (spawning.add(newLowerKey)) {
            Location loc = getSpawnLocation();
            if (loc != null) {
                if (!manager.addBot(newName, loc)) {
                    spawning.remove(newLowerKey);
                    return;
                }
                manager.spawnBotAsync(newName, success -> {
                    if (!Boolean.TRUE.equals(success)) {
                        spawning.remove(newLowerKey);
                        DebugLogger.log(plugin.getLogger(), "BotLifecycleManager: failed to spawn new bot '%s'", newName);
                    }
                });
            } else {
                spawning.remove(newLowerKey);
                plugin.getLogger().warning("[BotLifecycleManager] No spawn location available.");
            }
        }
    }

    private Location getSpawnLocation() {
        String worldName = config.getBotWorldName();
        World world = Bukkit.getWorld(worldName);
        if (world == null && !Bukkit.getWorlds().isEmpty()) {
            world = Bukkit.getWorlds().get(0);
        }
        return world != null ? new Location(world, 0, 64, 0) : null;
    }
}
