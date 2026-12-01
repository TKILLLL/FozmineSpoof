package org.phantam.fozminespoofcore.ai.collector;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class PlayerBehaviorCollectorTest {

    @TempDir
    Path tempDir;

    private MockedStatic<Bukkit> bukkitMock;
    private FozmineSpoofCore plugin;
    private FozminespoofApi bridge;
    private FakePlayerManager fakePlayerManager;
    private AiBehaviorConfig config;
    private LocalBehaviorBank bank;
    private AtomicLong clock;
    private PlayerBehaviorCollector collector;

    private Logger newSilentLogger() {
        Logger logger = Logger.getLogger("PlayerBehaviorCollectorTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        return logger;
    }

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(tempDir.resolve("ai-behavior.yml"), """
                enabled: true
                collector:
                  enabled: true
                  sample-interval-ticks: 2
                  afk-threshold-ms: 3000
                  max-ping-ms: 200
                  bank-capacity: 5000
                  motion-clip-ticks: 10
                  data-directory: "data"
                """);

        Logger logger = newSilentLogger();
        config = new AiBehaviorConfig(tempDir.toFile(), logger, null);
        bank = new LocalBehaviorBank(config, logger);
        clock = new AtomicLong(10_000L);

        plugin = mock(FozmineSpoofCore.class);
        bridge = mock(FozminespoofApi.class);
        fakePlayerManager = mock(FakePlayerManager.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.getBridge()).thenReturn(bridge);
        when(plugin.getFakePlayerManager()).thenReturn(fakePlayerManager);

        collector = new PlayerBehaviorCollector(plugin, config, bank, logger, clock::get);
    }

    @AfterEach
    void tearDown() {
        DebugLogger.setDebugEnabled(false);
        if (bukkitMock != null) {
            bukkitMock.close();
            bukkitMock = null;
        }
    }

    @Test
    @DisplayName("AFK filter skips stationary players exceeding afkThresholdMs (3000ms)")
    void testAfkFilter() {
        assertFalse(PlayerBehaviorCollector.isAfk(0.0, 0.0, 0.0f, 3000L, 3000L));
        assertTrue(PlayerBehaviorCollector.isAfk(0.0, 0.0, 0.0f, 3001L, 3000L));
        assertFalse(PlayerBehaviorCollector.isAfk(0.1, 0.0, 0.0f, 5000L, 3000L));
        assertFalse(PlayerBehaviorCollector.isAfk(0.0, 0.1, 0.0f, 5000L, 3000L));
        assertFalse(PlayerBehaviorCollector.isAfk(0.0, 0.0, 1.5f, 5000L, 3000L));

        assertTrue(PlayerBehaviorCollector.shouldSkipSample(false, GameMode.SURVIVAL, 50, 200, true));
        assertFalse(PlayerBehaviorCollector.shouldSkipSample(false, GameMode.SURVIVAL, 50, 200, false));
    }

    @Test
    @DisplayName("Ping > 200ms filter skips laggy players while accepting <= 200ms")
    void testPingFilter() {
        assertTrue(PlayerBehaviorCollector.isAcceptablePing(0, 200));
        assertTrue(PlayerBehaviorCollector.isAcceptablePing(200, 200));
        assertFalse(PlayerBehaviorCollector.isAcceptablePing(201, 200));

        assertTrue(PlayerBehaviorCollector.shouldSkipSample(false, GameMode.SURVIVAL, 201, 200, false));
        assertFalse(PlayerBehaviorCollector.shouldSkipSample(false, GameMode.SURVIVAL, 200, 200, false));
    }

    @Test
    @DisplayName("GameMode filter skips CREATIVE and SPECTATOR while accepting SURVIVAL and ADVENTURE")
    void testGameModeFilter() {
        assertTrue(PlayerBehaviorCollector.isAllowedGameMode(GameMode.SURVIVAL));
        assertTrue(PlayerBehaviorCollector.isAllowedGameMode(GameMode.ADVENTURE));
        assertFalse(PlayerBehaviorCollector.isAllowedGameMode(GameMode.CREATIVE));
        assertFalse(PlayerBehaviorCollector.isAllowedGameMode(GameMode.SPECTATOR));
        assertFalse(PlayerBehaviorCollector.isAllowedGameMode(null));

        assertTrue(PlayerBehaviorCollector.shouldSkipSample(false, GameMode.CREATIVE, 40, 200, false));
        assertTrue(PlayerBehaviorCollector.shouldSkipSample(false, GameMode.SPECTATOR, 40, 200, false));
    }

    @Test
    @DisplayName("Bot and NPC identification skips bridge fake players, online bots, and NPC metadata")
    void testBotAndNpcSkip() {
        UUID bridgeBotId = UUID.randomUUID();
        Player bridgeBot = mock(Player.class);
        when(bridgeBot.getUniqueId()).thenReturn(bridgeBotId);
        when(bridgeBot.getName()).thenReturn("BridgeBot");
        when(bridge.isFakePlayer(bridgeBotId)).thenReturn(true);
        assertTrue(collector.isBotOrNpc(bridgeBot));

        UUID onlineBotId = UUID.randomUUID();
        Player onlineBot = mock(Player.class);
        when(onlineBot.getUniqueId()).thenReturn(onlineBotId);
        when(onlineBot.getName()).thenReturn("OnlineBot");
        when(fakePlayerManager.isBotOnline("OnlineBot")).thenReturn(true);
        assertTrue(collector.isBotOrNpc(onlineBot));

        UUID citizensNpcId = UUID.randomUUID();
        Player citizensNpc = mock(Player.class);
        when(citizensNpc.getUniqueId()).thenReturn(citizensNpcId);
        when(citizensNpc.getName()).thenReturn("Shopkeeper");
        when(citizensNpc.hasMetadata("NPC")).thenReturn(true);
        assertTrue(collector.isBotOrNpc(citizensNpc));

        UUID realId = UUID.randomUUID();
        Player realPlayer = mock(Player.class);
        org.bukkit.Server server = mock(org.bukkit.Server.class);
        when(server.getOnlinePlayers()).thenReturn(List.of());
        when(realPlayer.getServer()).thenReturn(server);
        when(realPlayer.getUniqueId()).thenReturn(realId);
        when(realPlayer.getName()).thenReturn("RealHuman");
        when(realPlayer.hasMetadata("NPC")).thenReturn(false);
        assertFalse(collector.isBotOrNpc(realPlayer));
        assertTrue(collector.isBotOrNpc(null));
    }

    @Test
    @DisplayName("Sensitive auth and PM commands are strictly excluded while safe commands strip arguments")
    void testSensitiveCommandExclusion() {
        List<String> sensitive = List.of(
                "/login secret123",
                "/L pass",
                "/register pass pass",
                "/reg pw1 pw1",
                "/changepassword old new",
                "/auth token",
                "/msg Alex hi there",
                "/tell Bob secret",
                "/w Charlie psst",
                "/r reply text",
                "/whisper Dana hello",
                "/mail send Eve secret",
                "/email verify code",
                "/2fa 123456",
                "/essentials:msg Alex private",
                "/authme:login hunter2"
        );

        for (String cmd : sensitive) {
            assertTrue(PlayerBehaviorCollector.isSensitiveCommand(cmd), "Expected sensitive: " + cmd);
            assertNull(PlayerBehaviorCollector.filterAndNormalizeCommand(cmd), "Must exclude: " + cmd);
        }

        assertFalse(PlayerBehaviorCollector.isSensitiveCommand("/spawn"));
        assertEquals("/spawn", PlayerBehaviorCollector.filterAndNormalizeCommand("/Spawn"));
        assertEquals("/home", PlayerBehaviorCollector.filterAndNormalizeCommand("/home base1"));
        assertEquals("/is", PlayerBehaviorCollector.filterAndNormalizeCommand("/skyblock:is go"));
        assertNull(PlayerBehaviorCollector.filterAndNormalizeCommand("not a command"));
        assertNull(PlayerBehaviorCollector.filterAndNormalizeCommand("   "));
    }

    @Test
    @DisplayName("ContextVector normalization accurately maps health, food, entity distance/type, obstacle, and held item")
    void testContextVectorNormalization() {
        ContextVector combatVec = PlayerBehaviorCollector.buildContextVector(
                10.0, 20.0,
                14,
                4.0, 16.0,
                PlayerBehaviorCollector.classifyEntityType(true, true),
                true,
                Material.DIAMOND_SWORD
        );

        assertEquals(0.5, combatVec.getHealthRatio(), 1e-6);
        assertEquals(0.7, combatVec.getFoodRatio(), 1e-6);
        assertEquals(0.25, combatVec.getNearestEntityDist(), 1e-6);
        assertEquals(1.0, combatVec.getNearestEntityType(), 1e-6);
        assertEquals(1.0, combatVec.getFrontBlocked(), 1e-6);
        assertEquals(ContextVector.HeldItemCategory.WEAPON.getValue(), combatVec.getHeldItemCategory(), 1e-6);

        // Mob + Tool + no block
        ContextVector miningVec = PlayerBehaviorCollector.buildContextVector(
                20.0, 20.0,
                20,
                8.0, 16.0,
                PlayerBehaviorCollector.classifyEntityType(mock(Zombie.class)),
                false,
                Material.IRON_PICKAXE
        );
        assertEquals(0.5, miningVec.getNearestEntityDist(), 1e-6);
        assertEquals(0.5, miningVec.getNearestEntityType(), 1e-6);
        assertEquals(0.0, miningVec.getFrontBlocked(), 1e-6);
        assertEquals(ContextVector.HeldItemCategory.TOOL.getValue(), miningVec.getHeldItemCategory(), 1e-6);

        // No entity + Food + Empty
        assertEquals(ContextVector.HeldItemCategory.FOOD, PlayerBehaviorCollector.classifyHeldItem(Material.COOKED_BEEF));
        assertEquals(ContextVector.HeldItemCategory.EMPTY, PlayerBehaviorCollector.classifyHeldItem(Material.AIR));
        assertEquals(ContextVector.HeldItemCategory.EMPTY, PlayerBehaviorCollector.classifyHeldItem(null));
        assertEquals(0.0, PlayerBehaviorCollector.classifyEntityType(null), 1e-6);
    }

    @Test
    @DisplayName("TickFrame projection decomposes world delta into player-local forward/strafe and wraps yaw")
    void testTickFrameProjection() {
        // Yaw = 1 deg (wrapped from 359 -> 1 = +2 deg) faces South (+Z); moving +0.43 along +Z over 2 ticks => forward ~ 0.215
        MotionClip.TickFrame south = PlayerBehaviorCollector.projectTickFrame(
                0.0, 0.43, 0.0,
                359.0f, 1.0f, 0.0f, 2.5f,
                2, false, false, false, false
        );
        assertEquals(0.215f, south.forwardDelta(), 1e-3f);
        assertEquals(0.0f, south.strafeDelta(), 1e-2f);
        assertEquals(2.0f, south.deltaYaw(), 1e-4f);
        assertEquals(2.5f, south.deltaPitch(), 1e-4f);

        // Yaw = -179 deg (wrapped from +179 -> -179 = +2 deg) faces North (-Z); moving -0.43 along -Z => forward ~ 0.215
        MotionClip.TickFrame northWrap = PlayerBehaviorCollector.projectTickFrame(
                0.0, -0.43, 0.0,
                179.0f, -179.0f, 0.0f, 0.0f,
                2, false, false, false, false
        );
        assertEquals(0.215f, northWrap.forwardDelta(), 1e-3f);
        assertEquals(2.0f, northWrap.deltaYaw(), 1e-4f);

        // Yaw = 90 faces West (-X), moving -0.56 along -X over 2 ticks => forward = 0.28, strafe = 0
        MotionClip.TickFrame west = PlayerBehaviorCollector.projectTickFrame(
                -0.56, 0.0, 0.42,
                90.0f, 90.0f, 0.0f, 0.0f,
                2, true, true, false, true
        );
        assertEquals(0.28f, west.forwardDelta(), 1e-4f);
        assertEquals(0.0f, west.strafeDelta(), 1e-4f);
        assertTrue(west.jumping());
        assertTrue(west.sprinting());
        assertTrue(west.swinging());
    }

    @Test
    @DisplayName("Sampling loop, listeners, and shutdown flush end-to-end record valid player behavior and drop bots/AFK")
    void testSamplingAndListenersEndToEnd() {
        World world = mock(World.class);
        Block airBlock = mock(Block.class);
        when(airBlock.getType()).thenReturn(Material.AIR);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        when(world.getBlockAt(any(Location.class))).thenReturn(airBlock);

        UUID realId = UUID.randomUUID();
        Player realPlayer = mock(Player.class);
        org.bukkit.Server server = mock(org.bukkit.Server.class);
        when(server.getOnlinePlayers()).thenReturn(List.of());
        when(realPlayer.getServer()).thenReturn(server);
        when(realPlayer.getUniqueId()).thenReturn(realId);
        when(realPlayer.getName()).thenReturn("Human1");
        when(realPlayer.isOnline()).thenReturn(true);
        when(realPlayer.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(realPlayer.getPing()).thenReturn(45);
        when(realPlayer.getHealth()).thenReturn(16.0);
        when(realPlayer.getFoodLevel()).thenReturn(15);
        when(realPlayer.isOnGround()).thenReturn(true);
        when(realPlayer.isSprinting()).thenReturn(true);
        when(realPlayer.isSneaking()).thenReturn(false);
        when(realPlayer.hasMetadata("NPC")).thenReturn(false);
        PlayerInventory inv = mock(PlayerInventory.class);
        when(inv.getItemInMainHand()).thenReturn(new ItemStack(Material.DIAMOND_SWORD));
        when(realPlayer.getInventory()).thenReturn(inv);
        when(realPlayer.getNearbyEntities(16.0, 16.0, 16.0)).thenReturn(List.of());

        Location[] currentLoc = new Location[]{new Location(world, 0.0, 64.0, 0.0, 0.0f, 0.0f)};
        when(realPlayer.getLocation()).thenAnswer(invoc -> currentLoc[0].clone());

        UUID botId = UUID.randomUUID();
        Player botPlayer = mock(Player.class);
        when(botPlayer.getUniqueId()).thenReturn(botId);
        when(botPlayer.getName()).thenReturn("Bot1");
        when(botPlayer.isOnline()).thenReturn(true);
        when(bridge.isFakePlayer(botId)).thenReturn(true);

        bukkitMock = Mockito.mockStatic(Bukkit.class);
        bukkitMock.when(Bukkit::getOnlinePlayers).thenAnswer(invoc -> List.of(realPlayer, botPlayer));

        // First sample initializes tracking baseline
        collector.sampleOnlinePlayers();

        // motion-clip-ticks = 10, sample-interval-ticks = 2 => 5 frames complete 1 clip
        for (int step = 1; step <= 5; step++) {
            clock.addAndGet(100L);
            currentLoc[0] = new Location(world, 0.0, 64.0, step * 0.5, 0.0f, 0.0f);
            collector.sampleOnlinePlayers();
        }

        // Feed chat, commands (1 sensitive + 1 safe), eat, and low-HP damage
        collector.onAsyncPlayerChat(new AsyncPlayerChatEvent(true, realPlayer, "§aHello §feveryone!", Set.of()));
        collector.onAsyncPlayerChat(new AsyncPlayerChatEvent(true, botPlayer, "bot msg should be ignored", Set.of()));
        collector.onPlayerCommandPreprocess(new PlayerCommandPreprocessEvent(realPlayer, "/login mypassword"));
        collector.onPlayerCommandPreprocess(new PlayerCommandPreprocessEvent(realPlayer, "/spawn"));
        collector.onPlayerItemConsume(new PlayerItemConsumeEvent(realPlayer, new ItemStack(Material.COOKED_BEEF)));

        @SuppressWarnings("deprecation")
        EntityDamageByEntityEvent lowHpHit = new EntityDamageByEntityEvent(
                mock(Zombie.class), realPlayer, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 14.0
        );
        collector.onEntityDamageByEntity(lowHpHit);

        collector.flushBlockingOnShutdown();

        assertEquals(1, bank.size());
        assertTrue(Files.exists(bank.getStorageFile()));
        BehaviorSummarySnapshot snap = bank.snapshotSummary();
        assertEquals(1, snap.totalClips());
        assertEquals(15.0, snap.avgEatFoodLevel(), 1e-6);
        assertEquals(0.1, snap.avgRetreatHealthRatio(), 1e-6);
        assertEquals(1, snap.commandCounts().size());
        assertEquals(1, snap.commandCounts().get("/spawn"));
        assertEquals(List.of("Hello everyone!"), snap.recentChatSamples());

        // Quit cleans up tracking state safely
        collector.onPlayerQuit(new PlayerQuitEvent(realPlayer, "left"));
    }

    @Test
    @DisplayName("Admin/OP commands are filtered while normal player commands like /spawn and /is are kept")
    void testAdminAndOpCommandFiltering() {
        List<String> adminCommands = List.of(
                "/fp list", "/spoof ai status", "/fozminespoof reload", "/sp help",
                "/tp Alex", "/teleport Alex 0 64 0",
                "/gmc", "/gms", "/gma", "/gmsp", "/gamemode creative",
                "/invsee Steve", "/endersee Steve", "/enchant sharpness 5",
                "/give Steve diamond 64", "/i stone 64", "/item oak_log",
                "/op Steve", "/deop Steve", "/ban Steve", "/tempban Steve 1d",
                "/unban Steve", "/pardon Steve", "/kick Steve", "/mute Steve",
                "/reload", "/rl", "/stop", "/restart",
                "/spark profiler", "/timings report", "/lp user Steve", "/luckperms info",
                "/pex user", "/debug start", "/kill @e", "/summon zombie",
                "/setblock 0 64 0 stone", "/fill 0 64 0 1 65 1 air",
                "/we", "/worldedit version", "//wand",
                "/vanish", "/v", "/fly", "/god", "/heal", "/feed"
        );
        for (String cmd : adminCommands) {
            assertNull(PlayerBehaviorCollector.filterAndNormalizeCommand(cmd), "Must exclude admin command: " + cmd);
        }

        List<String> playerCommands = List.of("/spawn", "/is", "/home base", "/warp shop", "/kit starter", "/shop", "/ah", "/bal", "/tpa Steve", "/tpahere Steve");
        for (String cmd : playerCommands) {
            assertNotNull(PlayerBehaviorCollector.filterAndNormalizeCommand(cmd), "Must keep player command: " + cmd);
        }

        org.bukkit.Server server = mock(org.bukkit.Server.class);
        when(server.getOnlinePlayers()).thenReturn(List.of());

        Player opPlayer = mock(Player.class);
        when(opPlayer.getServer()).thenReturn(server);
        when(opPlayer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(opPlayer.getName()).thenReturn("AdminOP");
        when(opPlayer.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(opPlayer.getPing()).thenReturn(15);
        when(opPlayer.isOp()).thenReturn(true);

        Player normalPlayer = mock(Player.class);
        when(normalPlayer.getServer()).thenReturn(server);
        when(normalPlayer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(normalPlayer.getName()).thenReturn("NormalPlayer");
        when(normalPlayer.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(normalPlayer.getPing()).thenReturn(25);
        when(normalPlayer.isOp()).thenReturn(false);

        collector.onPlayerCommandPreprocess(new PlayerCommandPreprocessEvent(opPlayer, "/spawn"));
        collector.onPlayerCommandPreprocess(new PlayerCommandPreprocessEvent(normalPlayer, "/is home"));
        collector.onPlayerCommandPreprocess(new PlayerCommandPreprocessEvent(normalPlayer, "/spoof add Bot1"));
        collector.drainPendingToBank();

        BehaviorSummarySnapshot snap = bank.snapshotSummary();
        assertEquals(1, snap.commandCounts().size());
        assertEquals(1, snap.commandCounts().get("/is"));
    }

    @Test
    @DisplayName("Coalesces AI-COLLECT commit logs until >= 25 observations or >= 30s elapsed")
    void testCoalescedCommitLogging() {
        List<String> logs = new ArrayList<>();
        Logger capturingLogger = newSilentLogger();
        capturingLogger.setLevel(Level.ALL);
        capturingLogger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });

        PlayerBehaviorCollector tracedCollector = new PlayerBehaviorCollector(plugin, config, bank, capturingLogger, clock::get);
        org.bukkit.Server server = mock(org.bukkit.Server.class);
        when(server.getOnlinePlayers()).thenReturn(List.of());
        Player human = mock(Player.class);
        when(human.getServer()).thenReturn(server);
        when(human.getUniqueId()).thenReturn(UUID.randomUUID());
        when(human.getName()).thenReturn("Human1");
        when(human.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(human.getPing()).thenReturn(20);
        when(human.isOp()).thenReturn(false);

        DebugLogger.setDebugEnabled(true);

        // Drain 2 commands at t=10_000 -> below 25 and 0ms elapsed -> no commit log yet
        tracedCollector.onPlayerCommandPreprocess(new PlayerCommandPreprocessEvent(human, "/spawn"));
        tracedCollector.onPlayerCommandPreprocess(new PlayerCommandPreprocessEvent(human, "/home"));
        assertEquals(2, tracedCollector.drainPendingToBank());
        assertEquals(0, logs.stream().filter(m -> m.contains("Committed ")).count());

        // Advance >= 30_000ms -> next drain emits coalesced summary of the buffered observations
        clock.addAndGet(30_000L);
        tracedCollector.onPlayerCommandPreprocess(new PlayerCommandPreprocessEvent(human, "/is"));
        assertEquals(1, tracedCollector.drainPendingToBank());
        assertEquals(1, logs.stream().filter(m -> m.contains("Committed 3 observations to bank")).count());

        // Drain >= 25 observations within 1 second -> emits immediately on count threshold
        clock.addAndGet(500L);
        for (int i = 0; i < 25; i++) {
            tracedCollector.onPlayerCommandPreprocess(new PlayerCommandPreprocessEvent(human, "/spawn"));
        }
        assertEquals(25, tracedCollector.drainPendingToBank());
        assertEquals(1, logs.stream().filter(m -> m.contains("Committed 25 observations to bank")).count());
    }
}
