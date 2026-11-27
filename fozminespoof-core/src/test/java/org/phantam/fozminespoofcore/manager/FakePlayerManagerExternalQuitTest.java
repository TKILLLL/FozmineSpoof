package org.phantam.fozminespoofcore.manager;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofapi.database.IFakePlayerDatabase;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.ConfigManager;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class FakePlayerManagerExternalQuitTest {

    private MockedStatic<Bukkit> bukkitMock;
    private FozmineSpoofCore plugin;
    private IFakePlayerDatabase database;
    private ConfigManager configManager;
    private FozminespoofApi bridge;
    private BotLifecycleManager lifecycleManager;
    private BukkitScheduler scheduler;
    private List<Runnable> mainThreadTasks;
    private FakePlayerManager manager;

    @BeforeEach
    void setUp() {
        plugin = mock(FozmineSpoofCore.class);
        database = mock(IFakePlayerDatabase.class);
        configManager = mock(ConfigManager.class);
        bridge = mock(FozminespoofApi.class);
        lifecycleManager = mock(BotLifecycleManager.class);
        scheduler = mock(BukkitScheduler.class);
        mainThreadTasks = new ArrayList<>();

        Logger logger = Logger.getLogger("FakePlayerManagerExternalQuitTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);

        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.getConfigManager()).thenReturn(configManager);
        when(plugin.getBridge()).thenReturn(bridge);

        when(scheduler.runTask(any(Plugin.class), any(Runnable.class))).thenAnswer(inv -> {
            mainThreadTasks.add(inv.getArgument(1));
            return mock(BukkitTask.class);
        });
        when(scheduler.runTaskAsynchronously(any(Plugin.class), any(Runnable.class))).thenReturn(mock(BukkitTask.class));

        bukkitMock = Mockito.mockStatic(Bukkit.class);
        bukkitMock.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkitMock.when(Bukkit::getLogger).thenReturn(logger);

        manager = new FakePlayerManager(plugin, database);
        manager.setLifecycleManager(lifecycleManager);
    }

    @AfterEach
    void tearDown() {
        if (bukkitMock != null) {
            bukkitMock.close();
        }
    }

    @Test
    @DisplayName("handleExternalQuit notifies onBotExternalQuit and cleans bridge on next tick without zombie leak")
    void testHandleExternalQuitSchedulesNextTickBridgeCleanup() {
        UUID uuid = UUID.randomUUID();
        FakePlayerData data = FakePlayerData.builder()
                .name("Ares_")
                .uuid(uuid)
                .world("botworld")
                .active(true)
                .build();
        Player mockEntity = mock(Player.class);
        when(mockEntity.getUniqueId()).thenReturn(uuid);

        manager.updateCache(data);
        manager.getRegistry().register(data, mockEntity);

        manager.handleExternalQuit("Ares_");

        assertFalse(manager.isBotOnline("Ares_"));
        verify(lifecycleManager).onBotExternalQuit("Ares_");
        verify(lifecycleManager, never()).onBotDespawn(anyString());
        verify(bridge, never()).despawnPlayer(uuid);
        assertEquals(1, manager.getPendingBridgeCleanupCount());
        assertEquals(1, mainThreadTasks.size());

        // Execute next-tick cleanup after PlayerList.remove completes
        mainThreadTasks.get(0).run();

        verify(bridge).despawnPlayer(uuid);
        assertEquals(0, manager.getPendingBridgeCleanupCount());
    }

    @Test
    @DisplayName("Next-tick bridge cleanup is skipped if the same bot is back online")
    void testNextTickBridgeCleanupSkippedIfBotRejoined() {
        UUID uuid = UUID.randomUUID();
        FakePlayerData data = FakePlayerData.builder()
                .name("Ares_")
                .uuid(uuid)
                .world("botworld")
                .active(true)
                .build();
        Player mockEntity = mock(Player.class);
        when(mockEntity.getUniqueId()).thenReturn(uuid);

        manager.getRegistry().register(data, mockEntity);
        manager.handleExternalQuit("Ares_");
        assertEquals(1, mainThreadTasks.size());

        // Simulate bot re-joining before next tick runs
        manager.getRegistry().register(data, mockEntity);
        mainThreadTasks.get(0).run();

        verify(bridge, never()).despawnPlayer(uuid);
        assertEquals(0, manager.getPendingBridgeCleanupCount());
    }

    @Test
    @DisplayName("despawnAllOnShutdown drains pending external-quit bridge cleanups so no zombies remain")
    void testShutdownDrainsPendingBridgeCleanup() {
        UUID uuid = UUID.randomUUID();
        FakePlayerData data = FakePlayerData.builder()
                .name("KickedBot")
                .uuid(uuid)
                .world("botworld")
                .active(true)
                .build();
        Player mockEntity = mock(Player.class);
        when(mockEntity.getUniqueId()).thenReturn(uuid);

        manager.getRegistry().register(data, mockEntity);
        manager.handleExternalQuit("KickedBot");

        // Next-tick task cancelled by shutdown before running
        assertEquals(1, manager.getPendingBridgeCleanupCount());
        verify(bridge, never()).despawnPlayer(uuid);

        manager.despawnAllOnShutdown();

        verify(bridge).despawnPlayer(uuid);
        assertEquals(0, manager.getPendingBridgeCleanupCount());
    }
}
