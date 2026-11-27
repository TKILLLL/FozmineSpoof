package org.phantam.fozminespoofcore.manager;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.ConfigManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotLifecycleManagerTest {

    private MockedStatic<Bukkit> bukkitMock;
    private FozmineSpoofCore plugin;
    private FakePlayerManager manager;
    private ConfigManager config;
    private BukkitScheduler scheduler;
    private AtomicLong clock;
    private Logger testLogger;
    private List<LogRecord> logRecords;
    private List<BukkitTask> scheduledTasks;
    private List<Runnable> scheduledRunnables;
    private List<FakePlayerData> databaseBots;
    private BotLifecycleManager lifecycle;

    @BeforeEach
    void setUp() {
        clock = new AtomicLong(1_000_000L);
        logRecords = new ArrayList<>();
        testLogger = Logger.getLogger("BotLifecycleManagerTest-" + UUID.randomUUID());
        testLogger.setUseParentHandlers(false);
        testLogger.setLevel(Level.ALL);
        testLogger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logRecords.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });

        plugin = mock(FozmineSpoofCore.class);
        manager = mock(FakePlayerManager.class);
        config = mock(ConfigManager.class);
        scheduler = mock(BukkitScheduler.class);

        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(testLogger);
        when(config.getEffectiveBaseAmount()).thenReturn(10);
        when(config.getEffectivePercentRate()).thenReturn(0);
        when(config.getJoinQuitIntervalTicks()).thenReturn(20L);
        when(config.getLifetimeIntervalMillis()).thenReturn(1_800_000L);

        databaseBots = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            databaseBots.add(FakePlayerData.builder()
                    .name("Bot" + i)
                    .uuid(UUID.randomUUID())
                    .world("botworld")
                    .active(false)
                    .build());
        }
        when(manager.getAllDatabaseBots()).thenReturn(databaseBots);
        when(manager.getOnlineBotsData()).thenReturn(Collections.emptyList());
        when(manager.isBotOnline(anyString())).thenReturn(false);

        scheduledTasks = new ArrayList<>();
        scheduledRunnables = new ArrayList<>();
        when(scheduler.runTaskLater(any(Plugin.class), any(Runnable.class), anyLong())).thenAnswer(inv -> {
            Runnable runnable = inv.getArgument(1);
            scheduledRunnables.add(runnable);
            BukkitTask task = mockTask();
            scheduledTasks.add(task);
            return task;
        });

        bukkitMock = Mockito.mockStatic(Bukkit.class);
        bukkitMock.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkitMock.when(Bukkit::getMaxPlayers).thenReturn(100);
        bukkitMock.when(Bukkit::getOnlinePlayers).thenAnswer(inv -> Collections.emptyList());

        lifecycle = new BotLifecycleManager(plugin, manager, config, clock::get, false);
    }

    @AfterEach
    void tearDown() {
        if (bukkitMock != null) {
            bukkitMock.close();
        }
    }

    private BukkitTask mockTask() {
        BukkitTask task = mock(BukkitTask.class);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        doAnswer(inv -> {
            cancelled.set(true);
            return null;
        }).when(task).cancel();
        when(task.isCancelled()).thenAnswer(inv -> cancelled.get());
        return task;
    }

    private long warningCount() {
        return logRecords.stream().filter(r -> r.getLevel() == Level.WARNING).count();
    }

    @Test
    @DisplayName("Rapid short-lived external quits trip circuit at 5 faults, cancel pending tasks, and log one WARNING")
    void testRapidExternalQuitsTripCircuitAndCancelPendingTasks() {
        // Queue initial staggered spawns so we can verify they get cancelled on trip
        lifecycle.maintainBotCount();
        assertEquals(10, lifecycle.getPendingDelayedSpawnsCount());

        for (int i = 1; i <= 5; i++) {
            String bot = "Bot" + i;
            lifecycle.onBotSpawn(bot);
            clock.addAndGet(50L); // Kicked 1 tick after spawn
            lifecycle.onBotExternalQuit(bot);
        }

        assertTrue(lifecycle.isCircuitOpen(), "Circuit should open on 5th rapid external quit");
        assertEquals(1, lifecycle.getCircuitTripCount());
        assertEquals(clock.get() + 30_000L, lifecycle.getSpawnPausedUntilMillis());
        assertEquals(0, lifecycle.getPendingDelayedSpawnsCount(), "Pending staggered spawns must be cancelled");
        assertFalse(lifecycle.hasPendingMaintainTask(), "Pending maintain task must be cancelled");
        assertEquals(1L, warningCount(), "Should log exactly one WARNING on trip");

        // Additional external quits while OPEN should not re-trip or spam warnings
        lifecycle.onBotSpawn("Bot6");
        clock.addAndGet(50L);
        lifecycle.onBotExternalQuit("Bot6");
        assertEquals(1, lifecycle.getCircuitTripCount());
        assertEquals(1L, warningCount());

        // Calling maintainBotCount while paused must not schedule spawns
        int beforeTasks = scheduledTasks.size();
        lifecycle.maintainBotCount();
        assertEquals(beforeTasks, scheduledTasks.size());
        verify(manager, never()).spawnBotAsync(anyString(), any());
    }

    @Test
    @DisplayName("Planned despawns and long-lived external quits do not trip the circuit breaker")
    void testPlannedDespawnsAndLongLivedQuitsDoNotTrip() {
        for (int i = 1; i <= 8; i++) {
            String bot = "Bot" + i;
            lifecycle.onBotSpawn(bot);
            clock.addAndGet(100L);
            lifecycle.onBotDespawn(bot);
        }
        assertFalse(lifecycle.isCircuitOpen());
        assertEquals(0, lifecycle.getCircuitTripCount());

        for (int i = 9; i <= 15; i++) {
            String bot = "Bot" + i;
            lifecycle.onBotSpawn(bot);
            clock.addAndGet(BotLifecycleManager.SHORT_LIVED_QUIT_THRESHOLD_MS + 1_000L);
            lifecycle.onBotExternalQuit(bot);
        }
        assertFalse(lifecycle.isCircuitOpen());
        assertEquals(0, lifecycle.getCircuitTripCount());
    }

    @Test
    @DisplayName("Faults outside the 30s sliding window expire and do not trip the circuit")
    void testSlidingWindowExpiration() {
        for (int i = 1; i <= 4; i++) {
            String bot = "Bot" + i;
            lifecycle.onBotSpawn(bot);
            clock.addAndGet(50L);
            lifecycle.onBotExternalQuit(bot);
        }
        assertFalse(lifecycle.isCircuitOpen());

        // Advance past 30s fault window
        clock.addAndGet(BotLifecycleManager.FAULT_WINDOW_MS + 1_000L);

        lifecycle.onBotSpawn("Bot5");
        clock.addAndGet(50L);
        lifecycle.onBotExternalQuit("Bot5");

        assertFalse(lifecycle.isCircuitOpen(), "Older faults should have expired from the 30s window");
        assertEquals(0, lifecycle.getCircuitTripCount());
    }

    @Test
    @DisplayName("Half-open launches only 1 probe bot and escalates exponential backoff 30s -> 60s -> 120s -> 300s -> 300s")
    void testExponentialBackoffAndSingleHalfOpenProbe() {
        // Trigger initial trip (#1 -> 30s)
        for (int i = 1; i <= 5; i++) {
            lifecycle.onBotSpawn("Bot" + i);
            clock.addAndGet(50L);
            lifecycle.onBotExternalQuit("Bot" + i);
        }
        assertEquals(1, lifecycle.getCircuitTripCount());
        assertEquals(clock.get() + 30_000L, lifecycle.getSpawnPausedUntilMillis());

        long[] expectedNextBackoffs = {60_000L, 120_000L, 300_000L, 300_000L};
        for (int step = 0; step < expectedNextBackoffs.length; step++) {
            List<String> spawnedNames = new ArrayList<>();
            doAnswer(inv -> {
                spawnedNames.add(inv.getArgument(0));
                return null;
            }).when(manager).spawnBotAsync(anyString(), any());

            // Advance clock to backoff expiry
            clock.set(lifecycle.getSpawnPausedUntilMillis());
            lifecycle.maintainBotCount();

            assertTrue(lifecycle.isCircuitHalfOpen(), "Should enter HALF_OPEN after backoff");
            assertEquals(1, spawnedNames.size(), "Half-open must spawn exactly 1 probe bot");

            // Second maintainBotCount while probe is in flight must not spawn more bots
            lifecycle.maintainBotCount();
            assertEquals(1, spawnedNames.size(), "Must not spawn extra bots while probe is active");

            // Probe spawns then gets kicked 50ms later -> immediate re-trip with escalated backoff
            String probeBot = spawnedNames.get(0);
            lifecycle.onBotSpawn(probeBot);
            clock.addAndGet(50L);
            lifecycle.onBotExternalQuit(probeBot);

            assertTrue(lifecycle.isCircuitOpen());
            assertEquals(step + 2, lifecycle.getCircuitTripCount());
            assertEquals(clock.get() + expectedNextBackoffs[step], lifecycle.getSpawnPausedUntilMillis());
        }
        assertEquals(5L, warningCount(), "Should log one WARNING per trip");
    }

    @Test
    @DisplayName("Half-open probe surviving past 10s closes the circuit, resets trip count, and resumes scaling")
    void testHalfOpenProbeRecoveryResumesNormalScaling() {
        for (int i = 1; i <= 5; i++) {
            lifecycle.onBotSpawn("Bot" + i);
            clock.addAndGet(50L);
            lifecycle.onBotExternalQuit("Bot" + i);
        }
        assertTrue(lifecycle.isCircuitOpen());

        List<String> spawnedNames = new ArrayList<>();
        doAnswer(inv -> {
            String name = inv.getArgument(0);
            spawnedNames.add(name);
            return null;
        }).when(manager).spawnBotAsync(anyString(), any());

        clock.set(lifecycle.getSpawnPausedUntilMillis());
        lifecycle.maintainBotCount();
        assertTrue(lifecycle.isCircuitHalfOpen());
        assertEquals(1, spawnedNames.size());

        String probeBot = spawnedNames.get(0);
        lifecycle.onBotSpawn(probeBot);
        when(manager.isBotOnline(argThat(n -> n != null && n.equalsIgnoreCase(probeBot)))).thenReturn(true);

        // At 9s: still half-open
        clock.addAndGet(9_000L);
        lifecycle.maintainBotCount();
        assertTrue(lifecycle.isCircuitHalfOpen());
        assertEquals(1, spawnedNames.size());

        // Past 10s: circuit closes, trip count resets, and remaining 9 bots are scheduled
        clock.addAndGet(2_000L);
        lifecycle.maintainBotCount();
        assertFalse(lifecycle.isCircuitOpen());
        assertFalse(lifecycle.isCircuitHalfOpen());
        assertEquals(0, lifecycle.getCircuitTripCount());
        assertTrue(lifecycle.getPendingDelayedSpawnsCount() > 0, "Normal target scaling should resume");
    }

    @Test
    @DisplayName("Consecutive spawnBotAsync failures trip the circuit breaker")
    void testConsecutiveSpawnFailuresTripCircuit() {
        doAnswer(inv -> {
            Consumer<Boolean> cb = inv.getArgument(1);
            cb.accept(false);
            return null;
        }).when(manager).spawnBotAsync(anyString(), any());

        for (int i = 0; i < 5; i++) {
            lifecycle.spawnOneBot();
            clock.addAndGet(100L);
        }

        assertTrue(lifecycle.isCircuitOpen());
        assertEquals(1, lifecycle.getCircuitTripCount());
    }

    @Test
    @DisplayName("reload() resets open circuit breaker immediately")
    void testReloadResetsCircuitBreaker() {
        for (int i = 1; i <= 5; i++) {
            lifecycle.onBotSpawn("Bot" + i);
            clock.addAndGet(50L);
            lifecycle.onBotExternalQuit("Bot" + i);
        }
        assertTrue(lifecycle.isCircuitOpen());

        lifecycle.reload();
        assertFalse(lifecycle.isCircuitOpen());
        assertFalse(lifecycle.isCircuitHalfOpen());
        assertEquals(0, lifecycle.getCircuitTripCount());
        assertEquals(0L, lifecycle.getSpawnPausedUntilMillis());
    }

    @Test
    @DisplayName("Delayed maintainBotCount triggers are coalesced into a single tracked task cancelled on shutdown")
    void testMaintainTaskCoalescingAndShutdownCancel() {
        lifecycle.onBotDespawn("Bot1");
        lifecycle.onBotDespawn("Bot2");
        lifecycle.onBotDespawn("Bot3");

        assertEquals(1, scheduledTasks.size(), "Multiple despawns should coalesce into one delayed maintain task");
        assertTrue(lifecycle.hasPendingMaintainTask());

        lifecycle.shutdown();
        assertFalse(lifecycle.hasPendingMaintainTask());
        assertTrue(scheduledTasks.get(0).isCancelled(), "shutdown() must cancel the tracked maintain task");
    }
}
