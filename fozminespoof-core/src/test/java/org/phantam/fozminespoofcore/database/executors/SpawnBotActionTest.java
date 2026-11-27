package org.phantam.fozminespoofcore.database.executors;

import com.destroystokyo.paper.profile.PlayerProfile;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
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
import org.phantam.fozminespoofcore.chat.FakePlayerBroadcaster;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.manager.BotLifecycleManager;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;
import org.phantam.fozminespoofcore.manager.FakePlayerRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SpawnBotActionTest {

    private MockedStatic<Bukkit> bukkitMock;
    private FozmineSpoofCore plugin;
    private IFakePlayerDatabase database;
    private FakePlayerRegistry registry;
    private FakePlayerBroadcaster broadcaster;
    private BotLifecycleManager lifecycle;
    private FakePlayerManager fakePlayerManager;
    private ConfigManager configManager;
    private FozminespoofApi bridge;
    private BukkitScheduler scheduler;
    private PluginManager pluginManager;
    private World botWorld;
    private Location botSpawnLoc;
    private SpawnBotAction action;

    @BeforeEach
    void setUp() {
        plugin = mock(FozmineSpoofCore.class);
        database = mock(IFakePlayerDatabase.class);
        registry = new FakePlayerRegistry();
        broadcaster = mock(FakePlayerBroadcaster.class);
        lifecycle = mock(BotLifecycleManager.class);
        fakePlayerManager = mock(FakePlayerManager.class);
        configManager = mock(ConfigManager.class);
        bridge = mock(FozminespoofApi.class);
        scheduler = mock(BukkitScheduler.class);
        pluginManager = mock(PluginManager.class);
        botWorld = mock(World.class);

        when(botWorld.getName()).thenReturn("botworld");
        botSpawnLoc = new Location(botWorld, 0.0, 64.0, 0.0);
        when(botWorld.getSpawnLocation()).thenReturn(botSpawnLoc);

        Logger logger = Logger.getLogger("SpawnBotActionTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);

        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.getBridge()).thenReturn(bridge);
        when(plugin.getConfigManager()).thenReturn(configManager);
        when(plugin.getFakePlayerManager()).thenReturn(fakePlayerManager);

        when(configManager.getBotWorldName()).thenReturn("botworld");
        when(configManager.isHideInTab()).thenReturn(false);
        when(configManager.isRankWeightEnabled()).thenReturn(false);
        when(configManager.isJoinLeaveMessageEnable()).thenReturn(false);
        when(configManager.isFakePlayerJoinCommandsEnabled()).thenReturn(false);
        when(configManager.isConsoleJoinCommandsEnabled()).thenReturn(false);

        // Execute scheduled tasks immediately for deterministic ordering verification
        when(scheduler.runTaskAsynchronously(any(Plugin.class), any(Runnable.class))).thenAnswer(inv -> {
            ((Runnable) inv.getArgument(1)).run();
            return mock(BukkitTask.class);
        });
        when(scheduler.runTask(any(Plugin.class), any(Runnable.class))).thenAnswer(inv -> {
            ((Runnable) inv.getArgument(1)).run();
            return mock(BukkitTask.class);
        });

        bukkitMock = Mockito.mockStatic(Bukkit.class);
        bukkitMock.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkitMock.when(Bukkit::getPluginManager).thenReturn(pluginManager);
        bukkitMock.when(() -> Bukkit.getWorld("botworld")).thenReturn(botWorld);
        bukkitMock.when(() -> Bukkit.createProfile(any(UUID.class), anyString()))
                .thenReturn(mock(PlayerProfile.class));
        bukkitMock.when(Bukkit::getLogger).thenReturn(logger);

        action = new SpawnBotAction(plugin, database, registry, broadcaster);
        action.setLifecycleManager(lifecycle);
    }

    @AfterEach
    void tearDown() {
        if (bukkitMock != null) {
            bukkitMock.close();
        }
    }

    @Test
    @DisplayName("PlayerLoginEvent fires via prePlaceCheck strictly BEFORE placeNewPlayer/PlayerJoinEvent and only once")
    @SuppressWarnings("unchecked")
    void testPlayerLoginEventRunsBeforePlaceNewPlayer() {
        UUID uuid = UUID.randomUUID();
        FakePlayerData data = FakePlayerData.builder()
                .name("Ares_")
                .uuid(uuid)
                .world("botworld")
                .active(false)
                .build();
        when(fakePlayerManager.getBotData("Ares_")).thenReturn(data);

        Player spawnedEntity = mock(Player.class);
        when(spawnedEntity.getWorld()).thenReturn(botWorld);

        List<String> timeline = new ArrayList<>();
        doAnswer(inv -> {
            Event event = inv.getArgument(0);
            if (event instanceof AsyncPlayerPreLoginEvent) {
                timeline.add("AsyncPlayerPreLoginEvent");
            } else if (event instanceof PlayerLoginEvent) {
                timeline.add("PlayerLoginEvent");
            }
            return null;
        }).when(pluginManager).callEvent(any(Event.class));

        when(bridge.spawnPlayer(eq("Ares_"), eq(uuid), eq(botSpawnLoc), eq(false), any(Predicate.class)))
                .thenAnswer(inv -> {
                    Predicate<Player> prePlaceCheck = inv.getArgument(4);
                    assertNotNull(prePlaceCheck, "SpawnBotAction must pass prePlaceCheck predicate");
                    assertTrue(prePlaceCheck.test(spawnedEntity));
                    timeline.add("placeNewPlayer/PlayerJoinEvent");
                    return spawnedEntity;
                });

        AtomicBoolean callbackResult = new AtomicBoolean(false);
        action.executeAsync("Ares_", callbackResult::set);

        assertTrue(callbackResult.get());
        assertEquals(
                List.of("AsyncPlayerPreLoginEvent", "PlayerLoginEvent", "placeNewPlayer/PlayerJoinEvent"),
                timeline,
                "Exact Bukkit event sequence must be PreLogin -> Login -> placeNewPlayer/Join with no duplicate late Login"
        );
        assertTrue(registry.isOnline("Ares_"));
        verify(database).saveFakePlayer(any(FakePlayerData.class));
        verify(lifecycle).onBotSpawn("Ares_");
        verify(spawnedEntity, never()).teleport(any(Location.class));
    }

    @Test
    @DisplayName("Disallowed PlayerLoginEvent aborts before placeNewPlayer without registering or persisting")
    @SuppressWarnings("unchecked")
    void testDisallowedPlayerLoginEventAbortsCleanly() {
        UUID uuid = UUID.randomUUID();
        FakePlayerData data = FakePlayerData.builder()
                .name("DeniedBot")
                .uuid(uuid)
                .world("botworld")
                .active(false)
                .build();
        when(database.loadFakePlayer("DeniedBot")).thenReturn(Optional.of(data));

        Player candidateEntity = mock(Player.class);
        List<String> timeline = new ArrayList<>();

        doAnswer(inv -> {
            Event event = inv.getArgument(0);
            if (event instanceof AsyncPlayerPreLoginEvent) {
                timeline.add("AsyncPlayerPreLoginEvent");
            } else if (event instanceof PlayerLoginEvent loginEvent) {
                timeline.add("PlayerLoginEvent");
                loginEvent.disallow(PlayerLoginEvent.Result.KICK_OTHER, "blocked");
            }
            return null;
        }).when(pluginManager).callEvent(any(Event.class));

        when(bridge.spawnPlayer(eq("DeniedBot"), eq(uuid), eq(botSpawnLoc), eq(false), any(Predicate.class)))
                .thenAnswer(inv -> {
                    Predicate<Player> prePlaceCheck = inv.getArgument(4);
                    if (!prePlaceCheck.test(candidateEntity)) {
                        return null;
                    }
                    timeline.add("placeNewPlayer/PlayerJoinEvent");
                    return candidateEntity;
                });

        AtomicBoolean callbackResult = new AtomicBoolean(true);
        action.executeAsync("DeniedBot", callbackResult::set);

        assertFalse(callbackResult.get());
        assertEquals(List.of("AsyncPlayerPreLoginEvent", "PlayerLoginEvent"), timeline);
        assertFalse(registry.isOnline("DeniedBot"));
        verify(database, never()).saveFakePlayer(any());
        verify(lifecycle, never()).onBotSpawn(anyString());
    }

    @Test
    @DisplayName("Fallback teleport runs only if spawned entity ended up outside botworld")
    @SuppressWarnings("unchecked")
    void testFallbackTeleportWhenInWrongWorld() {
        UUID uuid = UUID.randomUUID();
        FakePlayerData data = FakePlayerData.builder()
                .name("StrayBot")
                .uuid(uuid)
                .world("botworld")
                .active(false)
                .build();
        when(fakePlayerManager.getBotData("StrayBot")).thenReturn(data);

        World overworld = mock(World.class);
        when(overworld.getName()).thenReturn("world");
        Player spawnedEntity = mock(Player.class);
        when(spawnedEntity.getWorld()).thenReturn(overworld);

        when(bridge.spawnPlayer(eq("StrayBot"), eq(uuid), eq(botSpawnLoc), eq(false), any(Predicate.class)))
                .thenAnswer(inv -> {
                    Predicate<Player> prePlaceCheck = inv.getArgument(4);
                    assertTrue(prePlaceCheck.test(spawnedEntity));
                    return spawnedEntity;
                });

        action.executeAsync("StrayBot", null);

        verify(spawnedEntity).teleport(botSpawnLoc);
    }

    @Test
    @DisplayName("FozminespoofApi default 5-arg spawnPlayer despawns and returns null when prePlaceCheck rejects")
    void testDefaultApiOverloadDespawnsOnRejectedCheck() {
        UUID uuid = UUID.randomUUID();
        Player mockPlayer = mock(Player.class);
        AtomicBoolean despawned = new AtomicBoolean(false);

        FozminespoofApi defaultApi = new FozminespoofApi() {
            @Override
            public Player spawnPlayer(String name, UUID id, Location loc, boolean hideTab) {
                return mockPlayer;
            }

            @Override
            public void despawnPlayer(UUID id) {
                if (uuid.equals(id)) {
                    despawned.set(true);
                }
            }

            @Override public void updatePlayerSkin(UUID id, String t, String s, boolean h) {}
            @Override public int getFakePlayersCount() { return 0; }
            @Override public boolean isFakePlayer(UUID id) { return false; }
            @Override public void sendKeepAlivePackets() {}
            @Override public void broadcastNMSChat(Player p, String m) {}
            @Override public void updatePlayerLatency(UUID id, int l) {}
        };

        Player result = defaultApi.spawnPlayer("Bot", uuid, botSpawnLoc, false, p -> false);
        assertNull(result);
        assertTrue(despawned.get(), "Default overload must despawn when prePlaceCheck returns false");
    }
}
