package org.phantam.fozminespoofcore.manager;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.phantam.fozminespoofapi.database.IFakePlayerDatabase;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.listener.ChatTabCompleteListener;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiHelperBotManagerTest {

    private MockedStatic<Bukkit> bukkitMock;
    private FozmineSpoofCore plugin;
    private AiConfig aiConfig;
    private ConfigManager configManager;
    private FakePlayerManager fakePlayerManager;
    private ChatTabCompleteListener tabListener;
    private World botWorld;
    private Logger testLogger;
    private List<LogRecord> logRecords;

    @BeforeEach
    void setUp() {
        logRecords = new ArrayList<>();
        testLogger = Logger.getLogger("AiHelperBotManagerTest-" + UUID.randomUUID());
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
        aiConfig = mock(AiConfig.class);
        configManager = mock(ConfigManager.class);
        fakePlayerManager = mock(FakePlayerManager.class);
        tabListener = mock(ChatTabCompleteListener.class);
        botWorld = mock(World.class);

        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(testLogger);
        when(plugin.getConfigManager()).thenReturn(configManager);
        when(plugin.getFakePlayerManager()).thenReturn(fakePlayerManager);
        when(plugin.getChatTabCompleteListener()).thenReturn(tabListener);

        when(configManager.getBotWorldName()).thenReturn("botworld");
        when(botWorld.getSpawnLocation()).thenReturn(new Location(botWorld, 0, 64, 0));

        bukkitMock = Mockito.mockStatic(Bukkit.class);
        bukkitMock.when(() -> Bukkit.getWorld("botworld")).thenReturn(botWorld);
        bukkitMock.when(Bukkit::getWorlds).thenReturn(List.of(botWorld));
        bukkitMock.when(Bukkit::getLogger).thenReturn(testLogger);
    }

    @AfterEach
    void tearDown() {
        if (bukkitMock != null) {
            bukkitMock.close();
        }
    }

    @Test
    @DisplayName("Normal mode startup leaves helperBotName null and does not delete built-in bot pool names")
    void testNormalModeStartupDoesNotDeleteBuiltInBot() {
        when(aiConfig.isEnabled()).thenReturn(false);
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("Alex");
        when(fakePlayerManager.getBotData("Alex")).thenReturn(FakePlayerData.builder()
                .name("Alex").uuid(UUID.randomUUID()).world("botworld").active(false).build());

        AiHelperBotManager manager = new AiHelperBotManager(plugin, aiConfig);
        assertNull(manager.getHelperBotName());

        manager.updateHelperBot();

        assertNull(manager.getHelperBotName());
        verify(fakePlayerManager, never()).removeBot(anyString());
        verify(fakePlayerManager, never()).spawnBotAsync(anyString(), any());
        verify(tabListener).syncChatCompletionsForAllPlayers();
    }

    @Test
    @DisplayName("Switching normal -> AI adds and spawns helper bot, deduplicates in-flight spawns, and syncs tab completions")
    @SuppressWarnings("unchecked")
    void testEnableSpawnsDeduplicatesAndSyncs() {
        when(aiConfig.isEnabled()).thenReturn(false);
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("FozmineBot");

        AiHelperBotManager manager = new AiHelperBotManager(plugin, aiConfig);
        assertNull(manager.getHelperBotName());

        // Switch to AI mode
        when(aiConfig.isEnabled()).thenReturn(true);
        when(fakePlayerManager.addBot(eq("FozmineBot"), any(Location.class))).thenReturn(true);

        List<Consumer<Boolean>> spawnCallbacks = new ArrayList<>();
        doAnswer(inv -> {
            spawnCallbacks.add(inv.getArgument(1));
            return null;
        }).when(fakePlayerManager).spawnBotAsync(eq("FozmineBot"), any(Consumer.class));

        manager.updateHelperBot();

        assertEquals("FozmineBot", manager.getHelperBotName());
        assertTrue(manager.isHelperBotSpawning());
        assertEquals(1, spawnCallbacks.size());

        // Second rapid updateHelperBot while spawn is still in flight must NOT spawn again
        manager.updateHelperBot();
        assertEquals(1, spawnCallbacks.size());

        // Complete spawn successfully
        when(fakePlayerManager.isBotOnline("FozmineBot")).thenReturn(true);
        spawnCallbacks.get(0).accept(true);

        assertFalse(manager.isHelperBotSpawning());
        assertTrue(manager.isHelperBotSpawned());
        verify(tabListener).syncChatCompletionsForAllPlayers();
        assertTrue(logRecords.stream().anyMatch(r -> r.getLevel() == Level.INFO
                && r.getMessage().contains("FozmineBot")));
    }

    @Test
    @DisplayName("Disabling AI while helper bot spawn is in flight cleans up stale spawn on callback")
    @SuppressWarnings("unchecked")
    void testDisableDuringInFlightSpawnRemovesStaleBotOnCompletion() {
        when(aiConfig.isEnabled()).thenReturn(true);
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("FozmineBot");
        when(fakePlayerManager.addBot(eq("FozmineBot"), any(Location.class))).thenReturn(true);

        List<Consumer<Boolean>> callbacks = new ArrayList<>();
        doAnswer(inv -> {
            callbacks.add(inv.getArgument(1));
            return null;
        }).when(fakePlayerManager).spawnBotAsync(eq("FozmineBot"), any(Consumer.class));

        AiHelperBotManager manager = new AiHelperBotManager(plugin, aiConfig);
        manager.updateHelperBot();
        assertEquals(1, callbacks.size());

        // Disable AI before async spawn completes
        when(aiConfig.isEnabled()).thenReturn(false);
        manager.updateHelperBot();
        assertNull(manager.getHelperBotName());

        // Now the stale spawn finishes -> callback must detect mismatch and immediately remove it
        callbacks.get(0).accept(true);
        verify(fakePlayerManager, atLeast(2)).removeBot("FozmineBot");
    }

    @Test
    @DisplayName("Renaming helper bot removes old bot and spawns new bot; spawn failure logs WARNING")
    @SuppressWarnings("unchecked")
    void testRenameAndSpawnFailureLogsWarning() {
        when(aiConfig.isEnabled()).thenReturn(true);
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("FozmineBot");
        when(fakePlayerManager.isBotOnline("FozmineBot")).thenReturn(true);

        AiHelperBotManager manager = new AiHelperBotManager(plugin, aiConfig);

        // Rename to HelpDesk
        when(aiConfig.getAiHelpBotName()).thenReturn("HelpDesk");
        when(fakePlayerManager.addBot(eq("HelpDesk"), any(Location.class))).thenReturn(true);
        doAnswer(inv -> {
            Consumer<Boolean> cb = inv.getArgument(1);
            cb.accept(false); // simulate spawn failure
            return null;
        }).when(fakePlayerManager).spawnBotAsync(eq("HelpDesk"), any(Consumer.class));

        manager.updateHelperBot();

        verify(fakePlayerManager).removeBot("FozmineBot");
        assertEquals("HelpDesk", manager.getHelperBotName());
        assertTrue(logRecords.stream().anyMatch(r -> r.getLevel() == Level.WARNING
                && r.getMessage().contains("Failed to spawn AI Helper Bot 'HelpDesk'")));
    }

    @Test
    @DisplayName("FakePlayerManager.reloadSystem(onComplete) applies cache swap on main thread before onComplete and drops stale overlapping reloads")
    void testFakePlayerManagerReloadSystemOrderingAndGenerationGuard() {
        IFakePlayerDatabase database = mock(IFakePlayerDatabase.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        bukkitMock.when(Bukkit::getScheduler).thenReturn(scheduler);

        List<Runnable> asyncTasks = new ArrayList<>();
        List<Runnable> mainTasks = new ArrayList<>();
        when(scheduler.runTaskAsynchronously(any(Plugin.class), any(Runnable.class))).thenAnswer(inv -> {
            asyncTasks.add(inv.getArgument(1));
            return mock(BukkitTask.class);
        });
        when(scheduler.runTask(any(Plugin.class), any(Runnable.class))).thenAnswer(inv -> {
            mainTasks.add(inv.getArgument(1));
            return mock(BukkitTask.class);
        });

        FakePlayerData bot1 = FakePlayerData.builder()
                .name("AlphaBot").uuid(UUID.randomUUID()).world("botworld").active(false).build();
        FakePlayerData bot2 = FakePlayerData.builder()
                .name("BetaBot").uuid(UUID.randomUUID()).world("botworld").active(false).build();

        when(database.loadAllPlayers())
                .thenReturn(List.of(bot1))
                .thenReturn(List.of(bot1, bot2));

        FakePlayerManager realFpm = new FakePlayerManager(plugin, database);
        when(plugin.getFakePlayerManager()).thenReturn(realFpm);

        AtomicInteger callback1Count = new AtomicInteger(0);
        AtomicInteger callback2Count = new AtomicInteger(0);
        AtomicBoolean callback2SawBetaBot = new AtomicBoolean(false);

        // Two overlapping reloads
        realFpm.reloadSystem(callback1Count::incrementAndGet);
        realFpm.reloadSystem(() -> {
            callback2Count.incrementAndGet();
            callback2SawBetaBot.set(realFpm.getBotData("BetaBot") != null);
        });

        assertEquals(2, asyncTasks.size());
        assertEquals(0, callback1Count.get(), "onComplete must not run before async DB load finishes");
        assertEquals(0, callback2Count.get());

        // Execute both async DB loads
        asyncTasks.get(0).run();
        asyncTasks.get(1).run();
        assertEquals(2, mainTasks.size());

        // Run main-thread tasks: generation #1 (stale) must be ignored; generation #2 applies cache BEFORE callback
        mainTasks.get(0).run();
        assertEquals(0, callback1Count.get(), "Stale reload callback must be skipped");
        assertNull(realFpm.getBotData("AlphaBot"), "Stale reload snapshot must not mutate botCache");

        mainTasks.get(1).run();
        assertEquals(1, callback2Count.get(), "Latest reload callback must run once");
        assertTrue(callback2SawBetaBot.get(), "botCache must already be updated before onComplete runs");
        assertNotNull(realFpm.getBotData("AlphaBot"));
        assertNotNull(realFpm.getBotData("BetaBot"));
    }
}
