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
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * High-performance, adaptive Bot Lifecycle Manager.
 * Manages bot session lifetimes, staggered joins/quits, target population scaling,
 * and circuit-breaker protection against rapid external kick/failure storms.
 */
public class BotLifecycleManager {

    static final long SHORT_LIVED_QUIT_THRESHOLD_MS = 10_000L;
    static final long FAULT_WINDOW_MS = 30_000L;
    static final int FAULT_TRIP_THRESHOLD = 5;
    static final long[] BACKOFF_STEPS_MS = {30_000L, 60_000L, 120_000L, 300_000L};

    enum CircuitState {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    private record BotSession(String canonicalName, long expireAt) {}
    private record CircuitTripInfo(int tripCount, long backoffMs, String reason) {}

    private final FozmineSpoofCore plugin;
    private final FakePlayerManager manager;
    private final ConfigManager config;
    private final LongSupplier clockMillis;
    private final boolean schedulersEnabled;

    private final Map<String, BotSession> botExpirationTimes = new ConcurrentHashMap<>();
    private final Map<String, Long> botSpawnTimes = new ConcurrentHashMap<>();
    private final Map<String, Long> despawnCooldowns = new ConcurrentHashMap<>();
    private final Set<String> spawning = ConcurrentHashMap.newKeySet();

    private final Queue<String> despawnQueue = new ConcurrentLinkedQueue<>();
    private final Set<String> pendingDespawnSet = ConcurrentHashMap.newKeySet();
    private final Set<BukkitTask> pendingSpawnTasks = ConcurrentHashMap.newKeySet();
    private final AtomicInteger pendingDelayedSpawns = new AtomicInteger(0);

    private final Object circuitLock = new Object();
    private final Deque<Long> recentFaultTimestamps = new ArrayDeque<>();
    private CircuitState circuitState = CircuitState.CLOSED;
    private int circuitTripCount = 0;
    private long spawnPausedUntilMillis = 0L;
    private boolean halfOpenProbeInFlight = false;
    private String halfOpenProbeBotLower = null;

    private final Object maintainTaskLock = new Object();
    private BukkitTask pendingMaintainTask;

    private BukkitRunnable lifecycleCheckTask;
    private BukkitRunnable maintenanceCheckTask;
    private BukkitRunnable despawnQueueTask;

    public BotLifecycleManager(FozmineSpoofCore plugin, FakePlayerManager manager, ConfigManager config) {
        this(plugin, manager, config, System::currentTimeMillis, true);
    }

    BotLifecycleManager(FozmineSpoofCore plugin, FakePlayerManager manager, ConfigManager config,
                        LongSupplier clockMillis, boolean startSchedulers) {
        this.plugin = plugin;
        this.manager = manager;
        this.config = config;
        this.clockMillis = (clockMillis != null) ? clockMillis : System::currentTimeMillis;
        this.schedulersEnabled = startSchedulers;

        if (startSchedulers) {
            startLifecycleCheck();
            startMaintenanceCheck();
            startDespawnQueueProcessor();
        }
    }

    public void reload() {
        cancelPendingSpawnTasks();
        cancelPendingMaintainTask();
        resetCircuitBreaker();
        if (schedulersEnabled) {
            startLifecycleCheck();
            startMaintenanceCheck();
            startDespawnQueueProcessor();
        }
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
        cancelPendingMaintainTask();
        resetCircuitBreaker();
        despawnQueue.clear();
        pendingDespawnSet.clear();
        spawning.clear();
        botExpirationTimes.clear();
        botSpawnTimes.clear();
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

    private void cancelPendingMaintainTask() {
        synchronized (maintainTaskLock) {
            if (pendingMaintainTask != null) {
                try {
                    pendingMaintainTask.cancel();
                } catch (Exception ignored) {
                }
                pendingMaintainTask = null;
            }
        }
    }

    private void resetCircuitBreaker() {
        synchronized (circuitLock) {
            recentFaultTimestamps.clear();
            circuitState = CircuitState.CLOSED;
            circuitTripCount = 0;
            spawnPausedUntilMillis = 0L;
            halfOpenProbeInFlight = false;
            halfOpenProbeBotLower = null;
        }
    }

    private void scheduleCoalescedMaintain() {
        if (!plugin.isEnabled() || isCircuitOpen()) {
            return;
        }
        synchronized (maintainTaskLock) {
            if (pendingMaintainTask != null && !pendingMaintainTask.isCancelled()) {
                return;
            }
            long delayTicks = Math.max(1L, config.getJoinQuitIntervalTicks());
            final boolean[] completed = new boolean[1];
            final BukkitTask[] holder = new BukkitTask[1];
            BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> {
                synchronized (maintainTaskLock) {
                    completed[0] = true;
                    if (pendingMaintainTask == holder[0]) {
                        pendingMaintainTask = null;
                    }
                }
                maintainBotCount();
            }, delayTicks);
            holder[0] = task;
            if (!completed[0]) {
                pendingMaintainTask = task;
            }
        }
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
        if (aiConfig != null && aiConfig.isEnabled() && aiConfig.isAiHelpEnabled()) {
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
        long now = clockMillis.getAsLong();

        spawning.remove(lowerName);
        despawnCooldowns.remove(lowerName);

        if (isAiHelperBot(name)) {
            botExpirationTimes.remove(lowerName);
            botSpawnTimes.remove(lowerName);
            return;
        }

        long sessionLifetime = config.getLifetimeIntervalMillis();
        botSpawnTimes.put(lowerName, now);
        botExpirationTimes.put(lowerName, new BotSession(name, now + sessionLifetime));

        DebugLogger.log(plugin.getLogger(), "BotLifecycleManager: %s spawned (Session lifetime: %.1fs).",
                name, sessionLifetime / 1000.0);
    }

    /**
     * Handles planned bot despawn cleanup and assigns an adaptive rejoin cooldown.
     * Intentional despawns do not count toward external-kick circuit-breaker faults.
     */
    public void onBotDespawn(String name) {
        if (name == null || name.isBlank()) return;
        String lowerName = name.toLowerCase(Locale.ROOT);
        long now = clockMillis.getAsLong();

        botExpirationTimes.remove(lowerName);
        Long spawnedAt = botSpawnTimes.remove(lowerName);
        spawning.remove(lowerName);
        pendingDespawnSet.remove(lowerName);

        if (isAiHelperBot(name)) {
            return;
        }

        boolean closedFromProbe = false;
        synchronized (circuitLock) {
            if (circuitState == CircuitState.HALF_OPEN && lowerName.equals(halfOpenProbeBotLower)) {
                if (spawnedAt != null && (now - spawnedAt) > SHORT_LIVED_QUIT_THRESHOLD_MS) {
                    closeCircuitLocked();
                    closedFromProbe = true;
                } else {
                    halfOpenProbeInFlight = false;
                    halfOpenProbeBotLower = null;
                }
            }
        }
        if (closedFromProbe) {
            plugin.getLogger().info("[BotLifecycleManager] Circuit breaker closed: probe bot survived health check; resuming normal bot scaling.");
        }

        long adaptiveCooldown = Math.max(5000L, config.getLifetimeIntervalMillis() / 2);
        despawnCooldowns.put(lowerName, now + adaptiveCooldown);

        scheduleCoalescedMaintain();
    }

    /**
     * Handles an unexpected external bot quit/kick (e.g., kicked by another plugin).
     * Short-lived external disconnects feed the sliding-window circuit breaker to prevent
     * infinite respawn storms.
     */
    public void onBotExternalQuit(String name) {
        if (name == null || name.isBlank()) return;
        String lowerName = name.toLowerCase(Locale.ROOT);
        long now = clockMillis.getAsLong();

        botExpirationTimes.remove(lowerName);
        Long spawnedAt = botSpawnTimes.remove(lowerName);
        spawning.remove(lowerName);
        pendingDespawnSet.remove(lowerName);

        if (isAiHelperBot(name)) {
            return;
        }

        long adaptiveCooldown = Math.max(5000L, config.getLifetimeIntervalMillis() / 2);
        despawnCooldowns.put(lowerName, now + adaptiveCooldown);

        boolean shortLived = (spawnedAt == null) || (now - spawnedAt) <= SHORT_LIVED_QUIT_THRESHOLD_MS;
        CircuitTripInfo tripInfo = null;
        boolean closedFromProbe = false;
        synchronized (circuitLock) {
            if (circuitState == CircuitState.OPEN) {
                return;
            }
            if (circuitState == CircuitState.HALF_OPEN) {
                if (lowerName.equals(halfOpenProbeBotLower)) {
                    if (shortLived) {
                        long livedMs = (spawnedAt != null) ? Math.max(0L, now - spawnedAt) : 0L;
                        tripInfo = tripCircuitLocked(now,
                                "probe bot '" + name + "' disconnected externally after " + livedMs + "ms");
                    } else {
                        closeCircuitLocked();
                        closedFromProbe = true;
                    }
                } else if (shortLived) {
                    long livedMs = (spawnedAt != null) ? Math.max(0L, now - spawnedAt) : 0L;
                    tripInfo = tripCircuitLocked(now,
                            "bot '" + name + "' disconnected externally after " + livedMs + "ms during half-open probe");
                }
            } else if (shortLived) {
                tripInfo = recordClosedFaultLocked(now,
                        "rapid external bot disconnects (<= " + (SHORT_LIVED_QUIT_THRESHOLD_MS / 1000L) + "s lifetime)");
            }
        }

        if (tripInfo != null) {
            handleCircuitTripped(tripInfo);
            return;
        }
        if (closedFromProbe) {
            plugin.getLogger().info("[BotLifecycleManager] Circuit breaker closed: probe bot survived health check; resuming normal bot scaling.");
        }

        scheduleCoalescedMaintain();
    }

    private void recordSpawnFailure(String lowerName) {
        long now = clockMillis.getAsLong();
        CircuitTripInfo tripInfo = null;
        synchronized (circuitLock) {
            if (circuitState == CircuitState.OPEN) {
                return;
            }
            if (circuitState == CircuitState.HALF_OPEN) {
                if (lowerName != null && (lowerName.equals(halfOpenProbeBotLower) || halfOpenProbeBotLower == null)) {
                    tripInfo = tripCircuitLocked(now, "probe bot failed to spawn");
                }
            } else {
                tripInfo = recordClosedFaultLocked(now, "consecutive bot spawn failures/disconnects");
            }
        }
        if (tripInfo != null) {
            handleCircuitTripped(tripInfo);
        }
    }

    private CircuitTripInfo recordClosedFaultLocked(long now, String reasonDetail) {
        pruneOldFaultsLocked(now);
        recentFaultTimestamps.addLast(now);
        if (recentFaultTimestamps.size() >= FAULT_TRIP_THRESHOLD) {
            int count = recentFaultTimestamps.size();
            return tripCircuitLocked(now,
                    count + " faults within " + (FAULT_WINDOW_MS / 1000L) + "s (" + reasonDetail + ")");
        }
        return null;
    }

    private CircuitTripInfo tripCircuitLocked(long now, String reason) {
        circuitTripCount++;
        long backoffMs = BACKOFF_STEPS_MS[Math.min(circuitTripCount - 1, BACKOFF_STEPS_MS.length - 1)];
        circuitState = CircuitState.OPEN;
        spawnPausedUntilMillis = now + backoffMs;
        recentFaultTimestamps.clear();
        halfOpenProbeInFlight = false;
        halfOpenProbeBotLower = null;
        return new CircuitTripInfo(circuitTripCount, backoffMs, reason);
    }

    private void handleCircuitTripped(CircuitTripInfo tripInfo) {
        cancelPendingSpawnTasks();
        cancelPendingMaintainTask();
        plugin.getLogger().warning(String.format(
                "[BotLifecycleManager] Circuit breaker tripped (#%d): %s. Pausing automatic bot spawning for %ds.",
                tripInfo.tripCount(), tripInfo.reason(), tripInfo.backoffMs() / 1000L));
    }

    private void pruneOldFaultsLocked(long now) {
        long cutoff = now - FAULT_WINDOW_MS;
        while (!recentFaultTimestamps.isEmpty() && recentFaultTimestamps.peekFirst() < cutoff) {
            recentFaultTimestamps.pollFirst();
        }
    }

    private void closeCircuitLocked() {
        circuitState = CircuitState.CLOSED;
        circuitTripCount = 0;
        spawnPausedUntilMillis = 0L;
        recentFaultTimestamps.clear();
        halfOpenProbeInFlight = false;
        halfOpenProbeBotLower = null;
    }

    /**
     * Closes a half-open circuit once its probe bot survives past {@link #SHORT_LIVED_QUIT_THRESHOLD_MS}.
     */
    void checkCircuitRecovery() {
        long now = clockMillis.getAsLong();
        boolean recovered = false;
        synchronized (circuitLock) {
            pruneOldFaultsLocked(now);
            if (circuitState == CircuitState.HALF_OPEN && halfOpenProbeInFlight && halfOpenProbeBotLower != null) {
                Long spawnedAt = botSpawnTimes.get(halfOpenProbeBotLower);
                boolean online = manager.isBotOnline(halfOpenProbeBotLower);
                if (spawnedAt != null && online && (now - spawnedAt) > SHORT_LIVED_QUIT_THRESHOLD_MS) {
                    closeCircuitLocked();
                    recovered = true;
                } else if (!online && !spawning.contains(halfOpenProbeBotLower)) {
                    // Probe vanished without triggering a quit/failure callback; allow next probe
                    halfOpenProbeInFlight = false;
                    halfOpenProbeBotLower = null;
                }
            }
        }
        if (recovered) {
            plugin.getLogger().info("[BotLifecycleManager] Circuit breaker closed: probe bot survived health check; resuming normal bot scaling.");
        }
    }

    private boolean isCircuitBlocked() {
        synchronized (circuitLock) {
            return circuitState != CircuitState.CLOSED;
        }
    }

    boolean isCircuitOpen() {
        synchronized (circuitLock) {
            return circuitState == CircuitState.OPEN;
        }
    }

    boolean isCircuitHalfOpen() {
        synchronized (circuitLock) {
            return circuitState == CircuitState.HALF_OPEN;
        }
    }

    int getCircuitTripCount() {
        synchronized (circuitLock) {
            return circuitTripCount;
        }
    }

    long getSpawnPausedUntilMillis() {
        synchronized (circuitLock) {
            return spawnPausedUntilMillis;
        }
    }

    boolean hasPendingMaintainTask() {
        synchronized (maintainTaskLock) {
            return pendingMaintainTask != null && !pendingMaintainTask.isCancelled();
        }
    }

    int getPendingDelayedSpawnsCount() {
        return pendingDelayedSpawns.get();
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
        if (!plugin.isEnabled() || isCircuitBlocked()) return;
        int initial = config.getEffectiveBaseAmount();
        if (initial <= 0) return;

        DebugLogger.log(plugin.getLogger(), "BotLifecycleManager: Queuing %d initial bots...", initial);
        scheduleStaggeredSpawns(initial);
    }

    private void scheduleStaggeredSpawns(int count) {
        if (!plugin.isEnabled() || count <= 0 || isCircuitBlocked()) return;

        int maxSlots = Math.max(0, Bukkit.getMaxPlayers() - Bukkit.getOnlinePlayers().size());
        int toSchedule = Math.min(count, maxSlots);
        if (toSchedule <= 0) return;

        long accumDelay = 0L;
        for (int i = 0; i < toSchedule; i++) {
            long delay = accumDelay;
            pendingDelayedSpawns.incrementAndGet();

            final boolean[] completed = new boolean[1];
            final BukkitTask[] holder = new BukkitTask[1];
            BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> {
                completed[0] = true;
                if (holder[0] != null) {
                    pendingSpawnTasks.remove(holder[0]);
                }
                pendingDelayedSpawns.updateAndGet(v -> Math.max(0, v - 1));

                if (!plugin.isEnabled() || isCircuitBlocked()) return;
                if (Bukkit.getOnlinePlayers().size() >= Bukkit.getMaxPlayers()) return;

                int realPlayers = getRealPlayersCount();
                int target = config.getEffectiveBaseAmount() + (int) (realPlayers * config.getEffectivePercentRate() / 100.0);
                int currentEffectiveBots = calculateEffectiveBotCount();

                if (currentEffectiveBots < target) {
                    trySpawnOneBot(false);
                }
            }, delay);
            holder[0] = task;
            if (!completed[0] && task != null) {
                pendingSpawnTasks.add(task);
            }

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
                checkCircuitRecovery();
                checkExpiredBots();
                cleanCooldowns();
            }
        };
        lifecycleCheckTask.runTaskTimer(plugin, checkTicks, checkTicks);
    }

    private void checkExpiredBots() {
        if (botExpirationTimes.isEmpty()) return;

        long now = clockMillis.getAsLong();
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
        long now = clockMillis.getAsLong();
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

    void maintainBotCount() {
        if (!plugin.isEnabled()) return;

        checkCircuitRecovery();

        int realPlayers = getRealPlayersCount();
        int effectiveBotCount = calculateEffectiveBotCount();
        int onlineCount = getOnlineManagedBotCount();

        int target = config.getEffectiveBaseAmount() + (int) (realPlayers * config.getEffectivePercentRate() / 100.0);

        DebugLogger.logFine(plugin.getLogger(),
                "BotLifecycleManager: maintainBotCount -> Effective=%d (Online=%d, Spawning=%d, PendingSpawn=%d, PendingDespawn=%d) | Target=%d",
                effectiveBotCount, onlineCount, spawning.size(), pendingDelayedSpawns.get(), pendingDespawnSet.size(), target);

        if (effectiveBotCount < target) {
            long now = clockMillis.getAsLong();
            boolean shouldProbe = false;
            synchronized (circuitLock) {
                if (circuitState == CircuitState.OPEN) {
                    if (now < spawnPausedUntilMillis) {
                        return;
                    }
                    circuitState = CircuitState.HALF_OPEN;
                    halfOpenProbeInFlight = true;
                    halfOpenProbeBotLower = null;
                    shouldProbe = true;
                } else if (circuitState == CircuitState.HALF_OPEN) {
                    if (halfOpenProbeInFlight) {
                        return;
                    }
                    halfOpenProbeInFlight = true;
                    halfOpenProbeBotLower = null;
                    shouldProbe = true;
                }
            }

            if (shouldProbe) {
                DebugLogger.log(plugin.getLogger(),
                        "BotLifecycleManager: circuit breaker half-open; launching single probe bot.");
                if (!trySpawnOneBot(true)) {
                    synchronized (circuitLock) {
                        if (circuitState == CircuitState.HALF_OPEN && halfOpenProbeBotLower == null) {
                            halfOpenProbeInFlight = false;
                        }
                    }
                }
                return;
            }

            int needed = target - effectiveBotCount;
            if (needed == 1) {
                trySpawnOneBot(false);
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
        trySpawnOneBot(false);
    }

    private boolean trySpawnOneBot(boolean isProbe) {
        if (!plugin.isEnabled()) return false;
        if (!isProbe && isCircuitBlocked()) return false;
        if (Bukkit.getOnlinePlayers().size() >= Bukkit.getMaxPlayers()) {
            DebugLogger.logFine(plugin.getLogger(), "BotLifecycleManager: server is at max capacity, skipping spawn.");
            return false;
        }

        Collection<FakePlayerData> allBots = manager.getAllDatabaseBots();
        long now = clockMillis.getAsLong();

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
                if (isProbe) {
                    synchronized (circuitLock) {
                        if (circuitState == CircuitState.HALF_OPEN) {
                            halfOpenProbeBotLower = lowerKey;
                        }
                    }
                }
                manager.spawnBotAsync(name, success -> {
                    if (!Boolean.TRUE.equals(success)) {
                        spawning.remove(lowerKey);
                        DebugLogger.log(plugin.getLogger(), "BotLifecycleManager: failed to spawn inactive bot '%s'", name);
                        recordSpawnFailure(lowerKey);
                    }
                });
                return true;
            }
            return false;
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
                    return false;
                }
                if (isProbe) {
                    synchronized (circuitLock) {
                        if (circuitState == CircuitState.HALF_OPEN) {
                            halfOpenProbeBotLower = newLowerKey;
                        }
                    }
                }
                manager.spawnBotAsync(newName, success -> {
                    if (!Boolean.TRUE.equals(success)) {
                        spawning.remove(newLowerKey);
                        DebugLogger.log(plugin.getLogger(), "BotLifecycleManager: failed to spawn new bot '%s'", newName);
                        recordSpawnFailure(newLowerKey);
                    }
                });
                return true;
            } else {
                spawning.remove(newLowerKey);
                plugin.getLogger().warning("[BotLifecycleManager] No spawn location available.");
            }
        }
        return false;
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
