package org.phantam.fozminespoofcore.manager;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofapi.database.IFakePlayerDatabase;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.FakePlayerBroadcaster;
import org.phantam.fozminespoofcore.database.executors.*;
import org.phantam.fozminespoofcore.tasks.PingJitterTask;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Central manager for fake player operations with high-performance in-memory caching.
 * <p>
 * Orchestrates all bot lifecycle actions (add, spawn, despawn, remove, reload)
 * and maintains a thread-safe RAM cache for O(1) lookups.
 * </p>
 */
public class FakePlayerManager {

    private final FozmineSpoofCore plugin;
    private final IFakePlayerDatabase database;
    private final FakePlayerRegistry registry;

    /**
     * RAM cache of all bot data (both online and offline) keyed by lowercase name (Locale.ROOT).
     */
    private final Map<String, FakePlayerData> botCache = new ConcurrentHashMap<>();

    /**
     * Per-bot in-flight spawn guard (lowercased names) to prevent concurrent duplicate entity spawns.
     */
    private final Set<String> spawningInFlight = ConcurrentHashMap.newKeySet();

    /**
     * UUIDs of externally-disconnected bots awaiting next-tick NMS bridge cleanup so
     * {@code PlayerList.remove} and MONITOR {@code PlayerQuitEvent} listeners complete first.
     */
    private final Set<UUID> pendingBridgeCleanup = ConcurrentHashMap.newKeySet();

    /**
     * Monotonic generation guard ensuring overlapping async database cache loads never apply stale snapshots
     * or run stale completion callbacks out of order.
     */
    private final AtomicLong cacheLoadGeneration = new AtomicLong(0L);

    private final AddBotAction addAction;
    private final SpawnBotAction spawnAction;
    private final DespawnBotAction despawnAction;
    private final RemoveBotAction removeAction;
    private final ReloadSystemAction reloadAction;
    private volatile BotLifecycleManager lifecycleManager;
    private volatile PingJitterTask pingJitterTask;

    public FakePlayerManager(FozmineSpoofCore plugin, IFakePlayerDatabase database) {
        this.plugin = plugin;
        this.database = database;
        this.registry = new FakePlayerRegistry();
        FakePlayerBroadcaster broadcaster = new FakePlayerBroadcaster(plugin.getConfigManager());

        this.addAction = new AddBotAction(plugin, database);
        this.spawnAction = new SpawnBotAction(plugin, database, registry, broadcaster);
        this.despawnAction = new DespawnBotAction(plugin, database, registry, broadcaster);
        this.removeAction = new RemoveBotAction(database, this.despawnAction);
        this.reloadAction = new ReloadSystemAction(plugin, database, registry);
    }

    /**
     * Preloads all database records into the RAM cache asynchronously.
     *
     * @param onComplete a callback executed on the main thread when loading completes
     */
    public void loadCacheFromDatabaseAsync(Runnable onComplete) {
        loadCacheFromDatabaseAsync(false, onComplete);
    }

    /**
     * Preloads all database records into the RAM cache asynchronously, optionally resetting
     * all persisted active flags first (used on server startup to clear crash-orphaned state).
     *
     * @param resetActiveFlags if true, resets all persisted {@code is_active} flags before loading
     * @param onComplete       a callback executed on the main thread when loading completes
     */
    public void loadCacheFromDatabaseAsync(boolean resetActiveFlags, Runnable onComplete) {
        if (!plugin.isEnabled()) {
            return;
        }
        final long generation = cacheLoadGeneration.incrementAndGet();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            Map<String, FakePlayerData> staged = null;
            boolean loadedOk = false;
            try {
                if (resetActiveFlags) {
                    database.resetAllActiveFlags();
                }

                Collection<FakePlayerData> all = database.loadAllPlayers();
                staged = new HashMap<>(all.size());
                for (FakePlayerData data : all) {
                    if (data != null && data.getName() != null && data.getName().length() <= 16) {
                        String key = data.getName().toLowerCase(Locale.ROOT);
                        // Keep active=true if the bot is currently online in the live registry
                        FakePlayerData effective = registry.isOnline(data.getName()) ? data.withActive(true) : data;
                        staged.put(key, effective);
                    }
                }
                loadedOk = true;
            } catch (Exception e) {
                plugin.getLogger().log(Level.SEVERE, "[FakePlayerManager] Error loading RAM cache: " + e.getMessage(), e);
            }

            final Map<String, FakePlayerData> finalStaged = staged;
            final boolean finalLoadedOk = loadedOk;
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!plugin.isEnabled() || generation != cacheLoadGeneration.get()) {
                        return;
                    }
                    if (finalLoadedOk && finalStaged != null) {
                        // Preserve any online bot or bot currently in-flight spawning on the main thread
                        for (FakePlayerData online : registry.getOnlineData()) {
                            if (online != null && online.getName() != null && online.getName().length() <= 16) {
                                finalStaged.put(online.getName().toLowerCase(Locale.ROOT), online.withActive(true));
                            }
                        }
                        for (String inFlightKey : spawningInFlight) {
                            FakePlayerData existing = botCache.get(inFlightKey);
                            if (existing != null) {
                                finalStaged.putIfAbsent(inFlightKey, existing);
                            }
                        }
                        botCache.putAll(finalStaged);
                        botCache.keySet().retainAll(finalStaged.keySet());
                        plugin.getLogger().info("[FakePlayerManager] Cached " + botCache.size() + " bots into RAM.");
                    }
                    if (onComplete != null) {
                        onComplete.run();
                    }
                });
            }
        });
    }

    /**
     * Updates the RAM cache with the given bot data.
     *
     * @param data the bot data to cache (must have a non-null name, otherwise ignored)
     */
    public void updateCache(FakePlayerData data) {
        if (data != null && data.getName() != null && data.getName().length() <= 16) {
            botCache.put(data.getName().toLowerCase(Locale.ROOT), data);
        }
    }

    /**
     * Removes a bot from the RAM cache.
     *
     * @param name the name of the bot to remove
     */
    public void removeFromCache(String name) {
        if (name != null) {
            botCache.remove(name.toLowerCase(Locale.ROOT));
        }
    }

    /**
     * Performs an O(1) case-insensitive lookup of a bot's data from the RAM cache.
     *
     * @param name the bot name
     * @return the cached {@link FakePlayerData}, or {@code null} if not found
     */
    public FakePlayerData getBotData(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        return botCache.get(name.toLowerCase(Locale.ROOT));
    }

    /**
     * Updates the stored Bukkit Player entity handle for an online bot
     * (e.g., after an NMS bridge skin update replaces the underlying ServerPlayer).
     *
     * @param name          the bot name
     * @param updatedEntity the replacement Bukkit Player entity
     */
    public void updateOnlineBotEntity(String name, Player updatedEntity) {
        if (name == null || updatedEntity == null) {
            return;
        }
        registry.updateEntity(name, updatedEntity);
    }

    /**
     * Adds a new fake player to the system (database + cache) without spawning it.
     *
     * @param name     the bot name (must be 3-16 alphanumeric characters or underscores)
     * @param location the spawn location (used for initial coordinates if present)
     * @return {@code true} if the bot was added successfully, {@code false} otherwise
     */
    public boolean addBot(String name, Location location) {
        if (name == null || name.length() < 3 || name.length() > 16 || !name.matches("^[a-zA-Z0-9_]+$")) {
            plugin.getLogger().warning("[FakePlayerManager] Cannot add bot '" + name + "': Name must be between 3 and 16 characters.");
            return false;
        }

        String key = name.toLowerCase(Locale.ROOT);
        if (botCache.containsKey(key)) {
            DebugLogger.log(plugin.getLogger(), "FakePlayerManager: addBot(%s) skipped - already exists", name);
            return false;
        }

        DebugLogger.log(plugin.getLogger(), "FakePlayerManager: addBot(%s)", name);

        UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
        String worldName = plugin.getConfigManager().getBotWorldName();
        FakePlayerData data = new FakePlayerData.Builder()
                .name(name)
                .uuid(uuid)
                .world(worldName)
                .location(0.0, 64.0, 0.0, 0.0f, 0.0f)
                .active(false)
                .build();
        updateCache(data);

        addAction.execute(new AddBotAction.Request(name, location));
        return true;
    }

    /**
     * Spawns a fake player asynchronously, making it visible in the world.
     * Deduplicates concurrent spawn requests for the same bot name.
     *
     * @param name     the bot name
     * @param callback consumer that receives {@code true} on success, {@code false} on failure
     */
    public void spawnBotAsync(String name, Consumer<Boolean> callback) {
        if (name == null || name.isBlank() || name.length() > 16 || !plugin.isEnabled()) {
            if (callback != null) callback.accept(false);
            return;
        }

        FakePlayerData cached = getBotData(name);
        String canonicalName = (cached != null) ? cached.getName() : name;
        String key = canonicalName.toLowerCase(Locale.ROOT);

        if (registry.isOnline(canonicalName) || !spawningInFlight.add(key)) {
            if (callback != null) callback.accept(false);
            return;
        }

        try {
            spawnAction.executeAsync(canonicalName, success -> {
                spawningInFlight.remove(key);
                if (Boolean.TRUE.equals(success)) {
                    FakePlayerData current = botCache.get(key);
                    if (current != null) {
                        updateCache(current.withActive(true));
                    }
                }
                if (callback != null) {
                    callback.accept(Boolean.TRUE.equals(success));
                }
            });
        } catch (Exception e) {
            spawningInFlight.remove(key);
            plugin.getLogger().log(Level.WARNING, "[FakePlayerManager] Error initiating spawn for '" + canonicalName + "': " + e.getMessage(), e);
            if (callback != null) {
                callback.accept(false);
            }
        }
    }

    /**
     * Despawns a bot synchronously, removing it from the world and updating its active state.
     *
     * @param name the bot name
     * @return {@code true} if the bot was despawned, {@code false} otherwise
     */
    public boolean despawnBot(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String canonicalName = resolveCanonicalName(name);
        FakePlayerData existing = registry.getData(canonicalName);
        if (existing == null) {
            existing = getBotData(canonicalName);
        }

        boolean result = Boolean.TRUE.equals(despawnAction.execute(canonicalName));
        if (result) {
            FakePlayerData cached = botCache.get(canonicalName.toLowerCase(Locale.ROOT));
            if (cached != null) {
                updateCache(cached.withActive(false));
            }
            if (existing != null && existing.getUuid() != null) {
                pendingBridgeCleanup.remove(existing.getUuid());
                if (pingJitterTask != null) {
                    pingJitterTask.removeBot(existing.getUuid());
                }
            }
        }
        return result;
    }

    /**
     * Permanently removes a bot from the system (despawns + deletes from database).
     *
     * @param name the bot name
     * @return {@code true} if the bot was removed successfully
     */
    public boolean removeBot(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String canonicalName = resolveCanonicalName(name);
        FakePlayerData existing = registry.getData(canonicalName);
        if (existing == null) {
            existing = getBotData(canonicalName);
        }

        boolean result = Boolean.TRUE.equals(removeAction.execute(canonicalName));
        if (result) {
            removeFromCache(canonicalName);
            spawningInFlight.remove(canonicalName.toLowerCase(Locale.ROOT));
            if (pingJitterTask != null && existing != null) {
                pingJitterTask.removeBot(existing.getUuid());
            }
        }
        return result;
    }

    /**
     * Reloads the bot system from the database and refreshes the RAM cache asynchronously.
     */
    public void reloadSystem() {
        reloadSystem(null);
    }

    /**
     * Reloads the bot system from the database, refreshes the RAM cache asynchronously,
     * and invokes {@code onComplete} on the main thread after the RAM cache swap completes.
     *
     * @param onComplete optional main-thread callback executed strictly after cache refresh
     */
    public void reloadSystem(Runnable onComplete) {
        reloadAction.execute(null);
        loadCacheFromDatabaseAsync(false, onComplete);
    }

    private String resolveCanonicalName(String name) {
        FakePlayerData online = registry.getData(name);
        if (online != null && online.getName() != null) {
            return online.getName();
        }
        FakePlayerData cached = getBotData(name);
        if (cached != null && cached.getName() != null) {
            return cached.getName();
        }
        return name;
    }

    // --- High Speed O(1) Memory Queries ---

    public Player getOnlineBotEntity(String name) {
        return registry.getEntity(name);
    }

    public Collection<FakePlayerData> getAllDatabaseBots() {
        return botCache.values();
    }

    public Collection<FakePlayerData> getOnlineBotsData() {
        return registry.getOnlineData();
    }

    public boolean isBotOnline(String name) {
        return registry.isOnline(name);
    }

    public boolean isBotSpawning(String name) {
        return name != null && !name.isBlank() && spawningInFlight.contains(name.toLowerCase(Locale.ROOT));
    }

    /**
     * Despawns all online bots during plugin shutdown and drains any pending bridge cleanups
     * from externally-kicked bots whose scheduled next-tick cleanup was cancelled on disable.
     */
    public void despawnAllOnShutdown() {
        spawningInFlight.clear();
        Collection<FakePlayerData> onlineData = this.getOnlineBotsData();
        if (onlineData != null && !onlineData.isEmpty()) {
            for (FakePlayerData bot : new ArrayList<>(onlineData)) {
                if (bot != null && bot.getName() != null) {
                    try {
                        despawnBot(bot.getName());
                    } catch (Exception e) {
                        plugin.getLogger().log(Level.WARNING, "[FakePlayerManager] Failed to despawn bot '" + bot.getName() + "' on shutdown: " + e.getMessage(), e);
                    }
                }
            }
        }

        if (!pendingBridgeCleanup.isEmpty()) {
            ArrayList<UUID> pendingUuids = new ArrayList<>(pendingBridgeCleanup);
            pendingBridgeCleanup.clear();
            if (plugin.getBridge() != null) {
                for (UUID uuid : pendingUuids) {
                    if (uuid != null) {
                        try {
                            plugin.getBridge().despawnPlayer(uuid);
                        } catch (Exception e) {
                            plugin.getLogger().log(Level.WARNING, "[FakePlayerManager] Failed to clean up bridge entry for '" + uuid + "' on shutdown: " + e.getMessage(), e);
                        }
                    }
                }
            }
        }
    }

    public void setLifecycleManager(BotLifecycleManager lifecycleManager) {
        this.lifecycleManager = lifecycleManager;
        if (this.spawnAction != null) this.spawnAction.setLifecycleManager(lifecycleManager);
        if (this.despawnAction != null) this.despawnAction.setLifecycleManager(lifecycleManager);
    }

    public void setPingJitterTask(PingJitterTask pingJitterTask) {
        this.pingJitterTask = pingJitterTask;
    }

    public PingJitterTask getPingJitterTask() {
        return this.pingJitterTask;
    }

    FakePlayerRegistry getRegistry() {
        return this.registry;
    }

    int getPendingBridgeCleanupCount() {
        return this.pendingBridgeCleanup.size();
    }

    /**
     * Handles an external quit event (e.g., when a bot is removed by another plugin).
     * Intentionally initiated despawns unregister from {@link FakePlayerRegistry} before firing
     * {@code PlayerQuitEvent}, so this method is a safe no-op for managed despawns and shutdowns.
     *
     * @param name the name of the bot that quit
     */
    public void handleExternalQuit(String name) {
        if (name == null || !registry.isOnline(name)) {
            return;
        }

        FakePlayerData onlineData = registry.getData(name);
        Player entity = registry.getEntity(name);
        String canonicalName = (onlineData != null && onlineData.getName() != null) ? onlineData.getName() : name;
        String lowerKey = canonicalName.toLowerCase(Locale.ROOT);
        UUID kickedUuid = (onlineData != null && onlineData.getUuid() != null)
                ? onlineData.getUuid()
                : (entity != null ? entity.getUniqueId() : null);

        registry.unregister(canonicalName);
        spawningInFlight.remove(lowerKey);

        FakePlayerData cached = botCache.get(lowerKey);
        FakePlayerData inactiveData = null;
        if (cached != null) {
            inactiveData = cached.withActive(false);
            updateCache(inactiveData);
        } else if (onlineData != null) {
            inactiveData = onlineData.withActive(false);
        }

        if (plugin.getRankWeightManager() != null && kickedUuid != null) {
            plugin.getRankWeightManager().resetRank(kickedUuid, entity);
        }
        if (pingJitterTask != null && kickedUuid != null) {
            pingJitterTask.removeBot(kickedUuid);
        }
        if (lifecycleManager != null) {
            lifecycleManager.onBotExternalQuit(canonicalName);
        }

        scheduleExternalBridgeCleanup(canonicalName, lowerKey, kickedUuid);

        if (plugin.isEnabled()) {
            final FakePlayerData toSave = inactiveData;
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                if (toSave != null) {
                    database.saveFakePlayer(toSave);
                } else {
                    database.loadFakePlayer(canonicalName)
                            .ifPresent(data -> database.saveFakePlayer(data.withActive(false)));
                }
            });
        }
    }

    private void scheduleExternalBridgeCleanup(String canonicalName, String lowerKey, UUID kickedUuid) {
        if (kickedUuid == null) {
            return;
        }
        pendingBridgeCleanup.add(kickedUuid);
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!pendingBridgeCleanup.remove(kickedUuid)) {
                    return;
                }
                if (plugin.isEnabled()
                        && !registry.isOnline(canonicalName)
                        && !spawningInFlight.contains(lowerKey)
                        && plugin.getBridge() != null) {
                    plugin.getBridge().despawnPlayer(kickedUuid);
                }
            });
        } else if (pendingBridgeCleanup.remove(kickedUuid) && plugin.getBridge() != null) {
            plugin.getBridge().despawnPlayer(kickedUuid);
        }
    }
}
