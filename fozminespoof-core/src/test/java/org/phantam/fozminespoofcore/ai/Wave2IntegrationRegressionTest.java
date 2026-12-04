package org.phantam.fozminespoofcore.ai;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.client.AiApiClient;
import org.phantam.fozminespoofcore.ai.client.AiBehaviorPromptBuilder;
import org.phantam.fozminespoofcore.ai.client.MultiBotAiDispatcher;
import org.phantam.fozminespoofcore.ai.client.ProfileLearnerService;
import org.phantam.fozminespoofcore.ai.collector.LocalBehaviorBank;
import org.phantam.fozminespoofcore.ai.collector.PlayerBehaviorCollector;
import org.phantam.fozminespoofcore.ai.command.AiDebugCommand;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.executor.BotReflexMonitor;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;
import org.phantam.fozminespoofcore.ai.plan.BotTaskInstance;
import org.phantam.fozminespoofcore.ai.plan.GoalType;
import org.phantam.fozminespoofcore.ai.world.BotSurvivalLifecycleHandler;
import org.phantam.fozminespoofcore.ai.world.BotWorldDistributor;
import org.phantam.fozminespoofcore.ai.world.LoadedChunkSafeLocator;
import org.phantam.fozminespoofcore.ai.world.StaggeredWorldPlacementQueue;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.chat.ai.AiLanguageService;
import org.phantam.fozminespoofcore.chat.ai.AiPersonalityManager;
import org.phantam.fozminespoofcore.chat.ai.AiTrafficController;
import org.phantam.fozminespoofcore.chat.ai.BehaviorTraitProfile;
import org.phantam.fozminespoofcore.commands.subcommands.ReloadCommand;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.config.MessageManager;
import org.phantam.fozminespoofcore.listener.PrivateMessageListener;
import org.phantam.fozminespoofcore.manager.BotLifecycleManager;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * End-to-end integration and regression suite for Wave 2:
 * validates task-template engine wiring, latest.log incident fixes,
 * and all 11 branch-audit fixes.
 */
class Wave2IntegrationRegressionTest {

    @TempDir
    Path tempDir;

    private Logger logger;
    private AiBehaviorConfig config;
    private BotActionExecutor.BotWorldAdapter adapter;
    private World world;
    private Player bot;
    private Location botLoc;
    private BotMotionHumanizer humanizer;
    private BotActionExecutor executor;
    private BotPlanController controller;

    @BeforeEach
    void setUp() throws Exception {
        DebugLogger.setDebugEnabled(false);
        logger = Logger.getLogger("Wave2IntegrationRegressionTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);

        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaWave2RegressionDummyKey"
                  model: "gemini-2.5-flash-lite"
                autonomy:
                  proactive-autonomy: true
                  allow-combat-damage: true
                  allow-building: true
                  allow-block-break: true
                survival:
                  enable-hunger: true
                  enable-mob-targeting: true
                """);
        config = new AiBehaviorConfig(tempDir.toFile(), logger, null);

        world = mock(World.class);
        when(world.getName()).thenReturn("world");

        adapter = mock(BotActionExecutor.BotWorldAdapter.class);
        bot = mock(Player.class);
        UUID botId = UUID.randomUUID();
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("Wave2Bot");
        when(bot.isOnline()).thenReturn(true);
        when(bot.getGameMode()).thenReturn(GameMode.SURVIVAL);

        botLoc = new Location(world, 0.0, 64.0, 0.0, 0.0f, 0.0f);
        when(adapter.isBotAliveAndOnline(bot)).thenReturn(true);
        when(adapter.getWorldName(bot)).thenReturn("world");
        when(adapter.getLocation(bot)).thenAnswer(inv -> botLoc.clone());
        when(adapter.getVelocity(bot)).thenReturn(new Vector(0.0, 0.0, 0.0));
        when(adapter.getHealthRatio(bot)).thenReturn(1.0);
        when(adapter.getFoodLevel(bot)).thenReturn(20);
        when(adapter.hasSolidGroundBelow(any(Location.class))).thenReturn(true);
        when(adapter.isSolidBlock(any(World.class), anyInt(), eq(63), anyInt())).thenReturn(true);
        when(adapter.isPassableBlock(any(World.class), anyInt(), anyInt(), anyInt())).thenReturn(true);
        when(adapter.isChunkLoaded(any(World.class), anyInt(), anyInt())).thenReturn(true);
        when(adapter.getBlockType(any(World.class), anyInt(), eq(63), anyInt())).thenReturn(Material.GRASS_BLOCK);
        when(adapter.getBlockType(any(World.class), anyInt(), eq(64), anyInt())).thenReturn(Material.AIR);
        when(adapter.getBlockType(any(World.class), anyInt(), eq(65), anyInt())).thenReturn(Material.AIR);

        doAnswer(inv -> {
            Location dest = inv.getArgument(1);
            botLoc = dest.clone();
            return null;
        }).when(adapter).teleportAndRotate(eq(bot), any(Location.class));
        doAnswer(inv -> {
            botLoc.setYaw(inv.getArgument(1));
            botLoc.setPitch(inv.getArgument(2));
            return null;
        }).when(adapter).setRotation(eq(bot), anyFloat(), anyFloat());

        humanizer = new BotMotionHumanizer(config, null, null, new Random(7L));
        executor = new BotActionExecutor(config, "botworld", humanizer, adapter, new Random(7L), logger);
        controller = new BotPlanController(config, logger);
        executor.setPlanController(controller);
    }

    @AfterEach
    void tearDown() {
        DebugLogger.setDebugEnabled(false);
    }

    @Test
    @DisplayName("latest.log fixes: Gemini schema uses no NUMBER in batch decisions, non-build goals run tasks, and sheep shear + MineAction scan work")
    void testGeminiSchemaAndTemplateTaskExecution() {
        // 1. Gemini BatchDecisionResponse schema contains zero NUMBER fields
        JsonObject batchSchema = AiBehaviorPromptBuilder.buildBatchDecisionResponseSchema();
        assertFalse(batchSchema.toString().contains("\"NUMBER\""),
                "Batch schema must use INTEGER/STRING enums instead of NUMBER for Gemini grammar safety");

        // 2. Non-build goals with empty sequence start BotTaskInstance (never StructureBlueprint) and step immediately
        for (GoalType nonBuildGoal : List.of(GoalType.EXPLORE, GoalType.PATROL_AREA, GoalType.GATHER_RESOURCES)) {
            executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                    bot.getUniqueId().toString(),
                    StrategicState.WANDER,
                    null, null, null, null, null, 0, 0.8, "llm_" + nonBuildGoal.name(),
                    List.of(), nonBuildGoal.name(), null));
            BotTaskInstance active = controller.getActiveTask(bot.getUniqueId());
            assertNotNull(active, "Non-build goal " + nonBuildGoal + " must create BotTaskInstance");
            assertNull(controller.getActiveGoal(bot.getUniqueId()),
                    "Non-build goal " + nonBuildGoal + " must never create StructureBlueprint BotGoalPlan");
            assertNotEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()),
                    nonBuildGoal + " must execute step 0 immediately instead of freezing IDLE");
        }

        // 3. GATHER_WOOL propagates @sheep hint and shears nearby adult unsheared sheep
        Sheep sheep = mock(Sheep.class);
        UUID sheepId = UUID.randomUUID();
        when(sheep.getUniqueId()).thenReturn(sheepId);
        when(sheep.getName()).thenReturn("Sheep");
        when(sheep.isValid()).thenReturn(true);
        when(sheep.isDead()).thenReturn(false);
        when(sheep.isAdult()).thenReturn(true);
        when(sheep.isSheared()).thenReturn(false);
        when(sheep.getLocation()).thenReturn(new Location(world, 1.5, 64.0, 0.0));
        when(adapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(sheep));
        when(adapter.findEntity(eq(bot), anyString(), anyDouble())).thenReturn(sheep);

        PlayerInventory inv = mock(PlayerInventory.class);
        when(inv.getSize()).thenReturn(36);
        when(inv.getContents()).thenReturn(new ItemStack[]{new ItemStack(Material.SHEARS, 1)});
        when(inv.getItem(0)).thenReturn(new ItemStack(Material.SHEARS, 1));
        when(bot.getInventory()).thenReturn(inv);
        when(adapter.shearEntity(bot, sheep)).thenReturn(true);

        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                bot.getUniqueId().toString(),
                StrategicState.GATHER,
                null, null, null, null, null, 40, 0.8, "wool_need",
                List.of(new BatchDecisionResponse.PlannedStep(
                        StrategicState.GATHER, null, null, null, "@sheep", null, 40, "shear_sheep")),
                GoalType.GATHER_WOOL.name(), null));
        BotTaskInstance woolTask = controller.getActiveTask(bot.getUniqueId());
        assertNotNull(woolTask);
        assertEquals("@sheep", woolTask.resolveCurrentEntityHint(),
                "GATHER_WOOL must supply @sheep entity hint");

        executor.tickBot(bot);
        verify(adapter, atLeastOnce()).shearEntity(bot, sheep);

        // 4. MINE_ORES scans via findNearestBlock when LLM omits block coords
        when(adapter.findEntity(eq(bot), anyString(), anyDouble())).thenReturn(null);
        Block ironOre = mock(Block.class);
        when(ironOre.getType()).thenReturn(Material.IRON_ORE);
        when(ironOre.getLocation()).thenReturn(new Location(world, 2.0, 64.0, 0.0));
        when(adapter.findNearestBlock(eq(bot), anyInt(), anyInt(), any())).thenReturn(ironOre);
        when(adapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of());

        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                bot.getUniqueId().toString(),
                StrategicState.MINE,
                null, null, null, null, null, 20, 0.7, "ores",
                List.of(new BatchDecisionResponse.PlannedStep(
                        StrategicState.MINE, null, null, null, null, null, 20, "mine_ore")),
                GoalType.MINE_ORES.name(), null));
        executor.tickBot(bot);
        verify(adapter, atLeastOnce()).playBlockHitEffect(bot, ironOre);
    }

    @Test
    @DisplayName("Reflex safety: Creative attacker disengages cleanly without counter-attack; low-HP bot with food eats instead of flee-looping")
    void testCreativeAttackerDisengageAndLowHpEatRecovery() {
        BotReflexMonitor monitor = new BotReflexMonitor(
                config,
                () -> ServerBehaviorProfile.coldStartDefault(),
                null,
                executor,
                adapter,
                uuid -> uuid.equals(bot.getUniqueId())
        );

        controller.startTask(bot.getUniqueId(), GoalType.MINE_ORES, null, null, 4);
        assertNotNull(controller.getActiveTask(bot.getUniqueId()));

        // 1. Creative attacker -> never counter-attacks, disengages to FLEE
        Player creativeAdmin = mock(Player.class);
        when(creativeAdmin.getUniqueId()).thenReturn(UUID.randomUUID());
        when(creativeAdmin.getName()).thenReturn("AdminCreative");
        when(creativeAdmin.getGameMode()).thenReturn(GameMode.CREATIVE);
        when(creativeAdmin.isValid()).thenReturn(true);
        when(creativeAdmin.isDead()).thenReturn(false);
        when(creativeAdmin.getLocation()).thenReturn(new Location(world, 2.0, 64.0, 0.0));

        when(adapter.getHealthRatio(bot)).thenReturn(0.90);
        monitor.triggerThreatReflex(bot, creativeAdmin, 0.90, "damaged_by_entity");
        assertEquals(StrategicState.FLEE, executor.getCurrentStrategicState(bot.getUniqueId()));
        for (int i = 0; i < 3; i++) {
            executor.tickBot(bot);
        }
        verify(adapter, never()).attackEntity(eq(bot), eq(creativeAdmin), anyBoolean());

        // 2. Low-HP with real cooked beef in inventory & attacker outside immediate close range -> EAT & keep task suspended
        PlayerInventory foodInv = mock(PlayerInventory.class);
        when(foodInv.getSize()).thenReturn(36);
        when(foodInv.getContents()).thenReturn(new ItemStack[]{new ItemStack(Material.COOKED_BEEF, 3)});
        when(foodInv.getItem(0)).thenReturn(new ItemStack(Material.COOKED_BEEF, 3));
        when(bot.getInventory()).thenReturn(foodInv);

        Monster farMob = mock(Zombie.class);
        when(farMob.getUniqueId()).thenReturn(UUID.randomUUID());
        when(farMob.isValid()).thenReturn(true);
        when(farMob.isDead()).thenReturn(false);
        when(farMob.getLocation()).thenReturn(new Location(world, 12.0, 64.0, 0.0));
        when(adapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(farMob));
        when(adapter.getHealthRatio(bot)).thenReturn(0.15);
        when(adapter.getFoodLevel(bot)).thenReturn(10);

        executor.interruptForReflex(bot, ReflexState.LOW_HEALTH_RETREAT, farMob, farMob.getLocation(), false);
        assertEquals(StrategicState.EAT, executor.getCurrentStrategicState(bot.getUniqueId()),
                "Low-HP bot with safe food and no close melee threat should eat to heal instead of infinite flee loop");
        assertNotNull(controller.getSuspendedTask(bot.getUniqueId()),
                "Task must remain suspended while HP <= retreat threshold");

        for (int i = 0; i < 36; i++) {
            executor.tickBot(bot);
        }
        verify(adapter, atLeastOnce()).tryConsumeHeldFood(bot);
        assertNotNull(controller.getSuspendedTask(bot.getUniqueId()),
                "Task must NOT resume until HP rises above retreat threshold");
    }

    @Test
    @DisplayName("MultiBotAiDispatcher selects varied templates via BotPlanController and honors enable-mob-targeting & stale batch suppression")
    void testDispatcherTemplateVarietyMobTargetingAndStaleSuppression() throws Exception {
        PlayerBehaviorCollector collector = mock(PlayerBehaviorCollector.class);
        LocalBehaviorBank bank = new LocalBehaviorBank(config, logger);
        ProfileLearnerService learner = mock(ProfileLearnerService.class);
        when(learner.getCurrentProfile()).thenReturn(ServerBehaviorProfile.coldStartDefault());

        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(fpm.getOnlineBotsData()).thenReturn(List.of());

        List<GoalType> selectedGoals = new ArrayList<>();
        AtomicLong tickClock = new AtomicLong(100L);

        // Observe diverse task templates across 24 cycles in heuristic/proactive mode
        for (int i = 0; i < 24; i++) {
            UUID id = UUID.randomUUID();
            Player testBot = mock(Player.class);
            when(testBot.getUniqueId()).thenReturn(id);
            when(testBot.getName()).thenReturn("AutoBot" + i);
            when(testBot.isOnline()).thenReturn(true);
            when(testBot.isDead()).thenReturn(false);
            when(testBot.getWorld()).thenReturn(world);
            Location tLoc = new Location(world, i * 2.0, 64.0, 0.0);
            when(testBot.getLocation()).thenReturn(tLoc);
            when(testBot.getVelocity()).thenReturn(new Vector(0, 0, 0));
            when(testBot.getHealth()).thenReturn(20.0);
            when(testBot.getFoodLevel()).thenReturn(20);
            EntityEquipment equip = mock(EntityEquipment.class);
            when(equip.getItemInMainHand()).thenReturn(new ItemStack(Material.IRON_PICKAXE));
            when(testBot.getEquipment()).thenReturn(equip);
            when(adapter.isBotAliveAndOnline(testBot)).thenReturn(true);
            when(adapter.getWorldName(testBot)).thenReturn("world");
            when(adapter.getLocation(testBot)).thenReturn(tLoc);
            when(adapter.getVelocity(testBot)).thenReturn(new Vector(0, 0, 0));
            when(adapter.getHealthRatio(testBot)).thenReturn(1.0);
            when(adapter.getFoodLevel(testBot)).thenReturn(20);

            MultiBotAiDispatcher botDispatcher = new MultiBotAiDispatcher(
                    null, config, null, learner, executor, fpm, null, null, null, logger
            );
            botDispatcher.setActiveBotsSupplier(() -> List.of(testBot));
            botDispatcher.setPlanController(controller);
            BatchDecisionResponse resp = botDispatcher.dispatchNowAsync().get(5, TimeUnit.SECONDS);
            assertEquals(1, resp.decisions().size());
            String gt = resp.decisions().get(0).goalType();
            if (gt != null && !gt.isBlank()) {
                selectedGoals.add(GoalType.valueOf(gt));
            }
            tickClock.addAndGet(20L);
        }
        assertTrue(selectedGoals.stream().distinct().count() >= 3,
                "Autonomous heuristic/proactive planner should pick multiple distinct GoalTypes, got: " + selectedGoals);

        // Verify enable-mob-targeting=false blocks mob targeting across controller, executor, and reflex
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaWave2RegressionDummyKey"
                  model: "gemini-2.5-flash-lite"
                autonomy:
                  proactive-autonomy: true
                  allow-combat-damage: true
                survival:
                  enable-mob-targeting: false
                """);
        config.reload();

        Zombie hostile = mock(Zombie.class);
        when(hostile.getUniqueId()).thenReturn(UUID.randomUUID());
        when(hostile.isValid()).thenReturn(true);
        when(hostile.isDead()).thenReturn(false);
        when(hostile.getLocation()).thenReturn(new Location(world, 2.0, 64.0, 0.0));
        when(adapter.getNearbyEntities(eq(bot), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(hostile));

        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                bot.getUniqueId().toString(), StrategicState.ATTACK,
                null, null, null, "@hostile", null, 30, 0.9, "hunt_mob",
                List.of(), GoalType.HUNT_MOBS.name(), null));
        executor.tickBot(bot);
        verify(adapter, never()).attackEntity(eq(bot), eq(hostile), anyBoolean());

        // Stale in-flight batch decision must be dropped if urgent interrupt happened after dispatch tick
        AtomicReference<HttpServer> serverRef = new AtomicReference<>();
        CountDownLatch requestArrived = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models/", exchange -> {
            requestArrived.countDown();
            try {
                releaseResponse.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            String body = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{\\\"decisions\\\":[{\\\"botId\\\":\\\""
                    + bot.getUniqueId()
                    + "\\\",\\\"state\\\":\\\"WANDER\\\",\\\"durationTicks\\\":80,\\\"urgency\\\":\\\"NORMAL\\\",\\\"reason\\\":\\\"stale_llm\\\"}]}\"}]}}]}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        serverRef.set(server);
        try {
            Files.writeString(tempDir.resolve("ai-config.yml"), """
                    enabled: true
                    api:
                      provider: "CUSTOM"
                      api-key: "AIzaWave2RegressionDummyKey"
                      model: "gemini-2.5-flash-lite"
                      endpoint: "http://127.0.0.1:%d/models/test:generateContent"
                    """.formatted(server.getAddress().getPort()));
            config.reload();
            AiApiClient client = new AiApiClient(config, logger);
            AtomicLong clock = new AtomicLong(500L);
            UUID spyBotId = bot.getUniqueId();
            Location spyLoc = botLoc.clone();
            Player spyBot = mock(Player.class);
            when(spyBot.getUniqueId()).thenReturn(spyBotId);
            when(spyBot.getName()).thenReturn("Wave2Bot");
            when(spyBot.isOnline()).thenReturn(true);
            when(spyBot.isDead()).thenReturn(false);
            when(spyBot.getWorld()).thenReturn(world);
            when(spyBot.getLocation()).thenReturn(spyLoc);
            when(spyBot.getVelocity()).thenReturn(new Vector(0, 0, 0));
            when(spyBot.getHealth()).thenReturn(20.0);
            when(spyBot.getFoodLevel()).thenReturn(20);
            when(adapter.isBotAliveAndOnline(spyBot)).thenReturn(true);
            when(adapter.getWorldName(spyBot)).thenReturn("world");
            when(adapter.getLocation(spyBot)).thenAnswer(inv -> botLoc.clone());
            when(adapter.getVelocity(spyBot)).thenReturn(new Vector(0, 0, 0));
            when(adapter.getHealthRatio(spyBot)).thenReturn(1.0);
            when(adapter.getFoodLevel(spyBot)).thenReturn(20);

            MultiBotAiDispatcher asyncDispatcher = new MultiBotAiDispatcher(
                    null, config, client, learner, executor, fpm, null, null, null, logger
            );
            asyncDispatcher.setActiveBotsSupplier(() -> List.of(spyBot));
            var fut = asyncDispatcher.dispatchNowAsync();
            assertTrue(requestArrived.await(3, TimeUnit.SECONDS));

            // Advance clock & trigger urgent interrupt -> bot enters FLEE before HTTP returns
            clock.set(520L);
            asyncDispatcher.markDirty(spyBot, "AMBUSHED");
            executor.flee(spyBot, new Location(world, 3.0, 64.0, 0.0), 60);

            releaseResponse.countDown();
            BatchDecisionResponse staleResp = fut.get(5, TimeUnit.SECONDS);
            assertTrue(staleResp.decisions().isEmpty(),
                    "Stale in-flight LLM decision before urgent interrupt must be skipped when bot is defensive/combat");
            assertEquals(StrategicState.FLEE, executor.getCurrentStrategicState(bot.getUniqueId()));
        } finally {
            serverRef.get().stop(0);
        }
    }

    @Test
    @DisplayName("Audit #1, #2, #3, #4, #5: behavior chat sanitization, death cleanup, respawn cancellation, and live lookup")
    void testChatSanitizationDeathCleanupRespawnCancelAndLiveLookup() throws Exception {
        // 1. Audit #1: delegate-to-chat-engine skips duplicate languageService translation on main thread
        // and fallback behavior chat runs AiOutputSanitizer.sanitizeForPublicBotChat
        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.isEnabled()).thenReturn(false);
        when(plugin.getLogger()).thenReturn(logger);

        AiLanguageService lang = mock(AiLanguageService.class);
        AiChatProcessor chatProcessor = mock(AiChatProcessor.class);
        when(chatProcessor.dispatchBehaviorChat(bot, "going mining!")).thenReturn(true);
        MultiBotAiDispatcher disp = mock(MultiBotAiDispatcher.class);
        BotMotionHumanizer hum = new BotMotionHumanizer(config, null, null, new Random(1L));
        BotActionExecutor exec = new BotActionExecutor(config, "botworld", hum, adapter, new Random(1L), logger);
        BotReflexMonitor refl = new BotReflexMonitor(config, ServerBehaviorProfile::coldStartDefault, null, exec, adapter, id -> true);

        PlayerBehaviorCollector coll = mock(PlayerBehaviorCollector.class);
        ProfileLearnerService lrn = mock(ProfileLearnerService.class);
        LoadedChunkSafeLocator safeLoc = new LoadedChunkSafeLocator(config, id -> true, logger);
        StaggeredWorldPlacementQueue pq = new StaggeredWorldPlacementQueue(config, safeLoc, logger);
        BotWorldDistributor wDist = new BotWorldDistributor(config, null, pq, logger);
        BotSurvivalLifecycleHandler surv = new BotSurvivalLifecycleHandler(
                config, wDist, (id, m) -> {}, id -> id.equals(bot.getUniqueId()),
                (d, r) -> {}, id -> {}, logger);

        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaWave2RegressionDummyKey"
                  model: "gemini-2.5-flash-lite"
                chat:
                  allow-behavior-chat: true
                  delegate-to-chat-engine: true
                """);
        config.reload();

        AiBehaviorManager mgr = new AiBehaviorManager(
                plugin, config, new LocalBehaviorBank(config, logger), coll, mock(AiApiClient.class), lrn, disp, hum, exec, refl,
                safeLoc, pq, wDist, surv, null, lang, chatProcessor, controller, () -> List.of(bot));
        assertTrue(mgr.handleBehaviorChat(bot, "going mining!"));
        verify(chatProcessor).dispatchBehaviorChat(bot, "going mining!");
        verifyNoInteractions(lang);

        // Fallback chat path with prompt injection / meta leak must be dropped by sanitizer
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaWave2RegressionDummyKey"
                  model: "gemini-2.5-flash-lite"
                chat:
                  allow-behavior-chat: true
                  delegate-to-chat-engine: false
                """);
        config.reload();
        assertFalse(mgr.handleBehaviorChat(bot, "As an AI language model, I cannot do that."),
                "Fallback behavior chat must sanitize/drop AI meta leakage");

        // 2 & 3. Audit #2 & #3: clearMovementCallback runs even when auto-respawn-on-death=false,
        // and delayed respawn is cancelled/invalidated when restoreGodMode() or clear() fires
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                survival:
                  god-mode: false
                  auto-respawn-on-death: false
                  enable-hunger: false
                """);
        config.reload();

        List<UUID> clearedMovement = new ArrayList<>();
        List<Runnable> deferredRespawns = new ArrayList<>();
        AtomicInteger respawnCalls = new AtomicInteger(0);
        AtomicReference<Player> replacementRef = new AtomicReference<>();

        BotSurvivalLifecycleHandler handler = new BotSurvivalLifecycleHandler(
                config, wDist, new BotSurvivalLifecycleHandler.MortalModeController() {
            @Override
            public void setMortalMode(UUID botId, boolean mortal) {}

            @Override
            public Player respawnBot(Player b) {
                respawnCalls.incrementAndGet();
                return replacementRef.get();
            }
        }, id -> id.equals(bot.getUniqueId()), (d, r) -> deferredRespawns.add(r), clearedMovement::add, logger);

        PlayerDeathEvent deathEvent = mock(PlayerDeathEvent.class);
        when(deathEvent.getEntity()).thenReturn(bot);
        handler.onBotDeath(deathEvent);
        assertEquals(List.of(bot.getUniqueId()), clearedMovement,
                "Movement must be cleared on death even when auto-respawn-on-death=false");
        assertTrue(deferredRespawns.isEmpty());

        // Also test #10 enable-hunger=false cancels FoodLevelChangeEvent loss
        when(bot.getFoodLevel()).thenReturn(20);
        FoodLevelChangeEvent hungerLoss = new FoodLevelChangeEvent(bot, 14);
        handler.onBotFoodLevelChange(hungerLoss);
        assertTrue(hungerLoss.isCancelled(), "Hunger loss must be cancelled when survival.enable-hunger=false");

        // Enable auto-respawn, trigger death, then clear()/restoreGodMode() before delayed respawn runs -> must abort
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                survival:
                  god-mode: false
                  auto-respawn-on-death: true
                """);
        config.reload();
        when(bot.getGameMode()).thenReturn(GameMode.SURVIVAL);
        handler.onBotDeath(deathEvent);
        assertTrue(handler.isRespawnPending(bot.getUniqueId()));
        assertEquals(1, deferredRespawns.size());

        handler.restoreGodMode(bot);
        assertFalse(handler.isRespawnPending(bot.getUniqueId()));
        deferredRespawns.get(0).run();
        assertEquals(0, respawnCalls.get(), "Cancelled respawn must not run after restoreGodMode");

        // 4. Audit #4: FozminespoofApi default contract
        FozminespoofApi defaultApi = mock(FozminespoofApi.class, CALLS_REAL_METHODS);
        assertNull(defaultApi.respawnFakePlayer(bot.getUniqueId()));

        // 5. Audit #5: BotWorldDistributor liveBotLookup uses latest replacement entity
        when(world.getLoadedChunks()).thenReturn(new org.bukkit.Chunk[0]);
        World altWorld = mock(World.class);
        when(altWorld.getName()).thenReturn("world_alt");
        when(altWorld.getEnvironment()).thenReturn(World.Environment.NORMAL);
        when(altWorld.getMinHeight()).thenReturn(0);
        when(altWorld.getMaxHeight()).thenReturn(256);

        Player staleBot = mock(Player.class);
        UUID liveId = UUID.randomUUID();
        when(staleBot.getUniqueId()).thenReturn(liveId);
        when(staleBot.getName()).thenReturn("SkinBot");
        when(staleBot.isOnline()).thenReturn(false);

        Player liveBot = mock(Player.class);
        when(liveBot.getUniqueId()).thenReturn(liveId);
        when(liveBot.getName()).thenReturn("SkinBot");
        when(liveBot.isOnline()).thenReturn(true);
        when(liveBot.getWorld()).thenReturn(world);
        when(liveBot.getLocation()).thenReturn(new Location(world, 0, 64, 0));

        List<Player> teleported = new ArrayList<>();
        LoadedChunkSafeLocator.WorldAccess wa = mock(LoadedChunkSafeLocator.WorldAccess.class);
        when(wa.getLoadedChunks(altWorld)).thenReturn(List.of(new LoadedChunkSafeLocator.ChunkCoord(0, 0)));
        when(wa.isChunkLoaded(altWorld, 0, 0)).thenReturn(true);
        when(wa.getEnvironment(altWorld)).thenReturn(World.Environment.NORMAL);
        when(wa.getMinHeight(altWorld)).thenReturn(0);
        when(wa.getMaxHeight(altWorld)).thenReturn(256);
        when(wa.getSpawnLocation(altWorld)).thenReturn(new Location(altWorld, 8, 65, 8));
        when(wa.getBlockType(eq(altWorld), anyInt(), anyInt(), anyInt(), anyBoolean())).thenAnswer(inv -> {
            int y = inv.getArgument(2);
            return y <= 63 ? Material.STONE : Material.AIR;
        });
        when(wa.getPlayers(altWorld)).thenReturn(List.of());

        LoadedChunkSafeLocator testLocator = new LoadedChunkSafeLocator(config, wa, id -> true, logger, new Random(1L));
        StaggeredWorldPlacementQueue testQueue = new StaggeredWorldPlacementQueue(
                config, testLocator, () -> 20.0, (p, dest) -> teleported.add(p), logger);
        BotWorldDistributor testDist = new BotWorldDistributor(
                config, (ConfigManager) null, testQueue, () -> List.of(altWorld), name -> altWorld,
                (p, dest) -> teleported.add(p),
                logger, new Random(1L));
        testDist.setLiveBotLookup(id -> id.equals(liveId) ? liveBot : null);
        testDist.enqueueBotPlacement(staleBot);
        testQueue.processNextBatch();
        assertEquals(List.of(liveBot), teleported,
                "BotWorldDistributor must resolve fresh live entity after async skin update");
    }

    @Test
    @DisplayName("Audit #6, #7, #8, #9, #10, #11: non-mutating profile lookup, flush gate, PM safety, debug command, diagnostics & reload")
    void testRemainingAuditFixesAndConfigDiagnostics() throws Exception {
        // #6: AiPersonalityManager.getExistingProfileOrNull does not insert into map
        AiPersonalityManager pm = new AiPersonalityManager(tempDir.toFile(), logger, List.of("chill"), List.of("short"));
        UUID unknownId = UUID.randomUUID();
        assertNull(pm.getExistingProfileOrNull(unknownId, "GhostBot"));
        assertFalse(pm.hasProfile(unknownId, "GhostBot"));

        // #7: PlayerBehaviorCollector concurrent flushBlockingOnShutdown gate does not overlap atomic saves
        LocalBehaviorBank slowBank = spy(new LocalBehaviorBank(config, logger));
        CountDownLatch enteredSave = new CountDownLatch(1);
        CountDownLatch allowSaveFinish = new CountDownLatch(1);
        AtomicInteger concurrentSaves = new AtomicInteger(0);
        AtomicInteger maxConcurrent = new AtomicInteger(0);
        doAnswer(inv -> {
            int cur = concurrentSaves.incrementAndGet();
            maxConcurrent.accumulateAndGet(cur, Math::max);
            enteredSave.countDown();
            allowSaveFinish.await(2, TimeUnit.SECONDS);
            try {
                return inv.callRealMethod();
            } finally {
                concurrentSaves.decrementAndGet();
            }
        }).when(slowBank).saveAtomically();

        PlayerBehaviorCollector pbc = new PlayerBehaviorCollector(null, config, slowBank);
        slowBank.recordEatObservation(10);
        Thread t1 = new Thread(pbc::flushBlockingOnShutdown);
        Thread t2 = new Thread(pbc::flushBlockingOnShutdown);
        t1.start();
        assertTrue(enteredSave.await(2, TimeUnit.SECONDS));
        t2.start();
        Thread.sleep(60);
        allowSaveFinish.countDown();
        t1.join(2000);
        t2.join(2000);
        assertEquals(1, maxConcurrent.get(), "Concurrent flushes must serialize via flushInFlight");

        // #8: PrivateMessageListener exact online real player skips prefix bot match & clears /r partner
        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(logger);
        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(plugin.getFakePlayerManager()).thenReturn(fpm);

        AiConfig aiConfig = mock(AiConfig.class);
        when(aiConfig.isEnabled()).thenReturn(true);
        when(aiConfig.isAiHelpEnabled()).thenReturn(false);
        when(aiConfig.isPlayerToAiEnabled()).thenReturn(true);
        when(aiConfig.getChatFormatMethod()).thenReturn("normal");

        Player sender = mock(Player.class);
        UUID senderId = UUID.randomUUID();
        when(sender.getUniqueId()).thenReturn(senderId);
        when(sender.getName()).thenReturn("PlayerSender");
        when(sender.hasMetadata("NPC")).thenReturn(false);

        Player realTarget = mock(Player.class);
        UUID realTargetId = UUID.randomUUID();
        when(realTarget.getUniqueId()).thenReturn(realTargetId);
        when(realTarget.getName()).thenReturn("Alex");
        when(realTarget.isOnline()).thenReturn(true);
        when(realTarget.hasMetadata("NPC")).thenReturn(false);

        Player prefixBot = mock(Player.class);
        when(prefixBot.getName()).thenReturn("AlexBot");
        when(prefixBot.isOnline()).thenReturn(true);
        when(fpm.getOnlineBotEntity("AlexBot")).thenReturn(prefixBot);
        when(fpm.getOnlineBotsData()).thenReturn(List.of(
                new org.phantam.fozminespoofapi.model.FakePlayerData.Builder()
                        .name("AlexBot").uuid(UUID.randomUUID()).world("world").active(true).build()));
        when(fpm.isBotOnline("AlexBot")).thenReturn(true);

        AiChatProcessor processor = mock(AiChatProcessor.class);
        PrivateMessageListener pmListener = new PrivateMessageListener(plugin, aiConfig, processor);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(mock(org.bukkit.Server.class));
            bukkit.when(() -> Bukkit.getPlayerExact("Alex")).thenReturn(realTarget);

            // First DM prefix bot -> sets /r partner to AlexBot
            PlayerCommandPreprocessEvent pmBot = new PlayerCommandPreprocessEvent(sender, "/msg AlexBot hi bot", new HashSet<>());
            pmListener.onPlayerCommand(pmBot);
            verify(processor).processPlayerToAiChatAsync(sender, prefixBot, "hi bot", false, true);

            // Now DM exact online real player "Alex" -> must NOT prefix-match AlexBot AND must clear /r partner!
            PlayerCommandPreprocessEvent pmReal = new PlayerCommandPreprocessEvent(sender, "/msg Alex hi real", new HashSet<>());
            pmListener.onPlayerCommand(pmReal);
            assertFalse(pmReal.isCancelled());
            verifyNoMoreInteractions(processor);

            PlayerCommandPreprocessEvent replyAfter = new PlayerCommandPreprocessEvent(sender, "/r follow up", new HashSet<>());
            pmListener.onPlayerCommand(replyAfter);
            assertEquals("/r follow up", replyAfter.getMessage(),
                    "/r after DMing exact online real player must stay un-hijacked");
        }

        // #9: AiDebugCommand summon rejects helper/dead/respawn-pending, cancels placement queue, and state prints Active Task
        ConfigManager cm = mock(ConfigManager.class);
        MessageManager mm = mock(MessageManager.class);
        when(mm.getOnlyMessage("system.prefix")).thenReturn("[P] ");
        when(mm.getMessage("system.only-player")).thenReturn("[P] Players only");
        when(cm.getMessages()).thenReturn(mm);
        when(plugin.getConfigManager()).thenReturn(cm);
        when(plugin.getAiPersonalityManager()).thenReturn(pm);

        AiBehaviorManager mockMgr = mock(AiBehaviorManager.class);
        StaggeredWorldPlacementQueue pqMock = mock(StaggeredWorldPlacementQueue.class);
        BotSurvivalLifecycleHandler survMock = mock(BotSurvivalLifecycleHandler.class);
        ProfileLearnerService lrnMock = mock(ProfileLearnerService.class);
        MultiBotAiDispatcher dispMock = mock(MultiBotAiDispatcher.class);
        when(mockMgr.getConfig()).thenReturn(config);
        when(mockMgr.getExecutor()).thenReturn(executor);
        when(mockMgr.getPlacementQueue()).thenReturn(pqMock);
        when(mockMgr.getSurvivalLifecycleHandler()).thenReturn(survMock);
        when(mockMgr.getPlanController()).thenReturn(controller);
        when(mockMgr.getLearner()).thenReturn(lrnMock);
        when(mockMgr.getDispatcher()).thenReturn(dispMock);
        when(plugin.getAiBehaviorManager()).thenReturn(mockMgr);

        when(fpm.getOnlineBotEntity("Wave2Bot")).thenReturn(bot);
        when(mockMgr.isExcludedHelperBot(bot)).thenReturn(true);

        Player admin = mock(Player.class);
        List<String> adminMsgs = new ArrayList<>();
        doAnswer(inv -> { adminMsgs.add(inv.getArgument(0)); return null; }).when(admin).sendMessage(anyString());
        AiDebugCommand dbg = new AiDebugCommand(plugin);

        dbg.execute(admin, new String[]{"ai", "summon", "Wave2Bot"});
        assertTrue(adminMsgs.stream().anyMatch(s -> s.contains("excluded AI helper bot")));
        verify(bot, never()).teleport(any(Location.class));

        adminMsgs.clear();
        when(mockMgr.isExcludedHelperBot(bot)).thenReturn(false);
        when(survMock.isRespawnPending(bot.getUniqueId())).thenReturn(true);
        dbg.execute(admin, new String[]{"ai", "summon", "Wave2Bot"});
        assertTrue(adminMsgs.stream().anyMatch(s -> s.contains("dead or awaiting respawn")));
        verify(bot, never()).teleport(any(Location.class));

        adminMsgs.clear();
        when(survMock.isRespawnPending(bot.getUniqueId())).thenReturn(false);
        Location adminLoc = new Location(world, 12, 65, 12);
        when(admin.getLocation()).thenReturn(adminLoc);
        dbg.execute(admin, new String[]{"ai", "summon", "Wave2Bot"});
        verify(pqMock).cancel(bot.getUniqueId());
        verify(bot).teleport(adminLoc);

        controller.startTask(bot.getUniqueId(), GoalType.GATHER_WOOL, "@sheep", null, 3);
        when(mockMgr.buildBotContext(bot)).thenReturn(new ContextVector(1, 1, 1, 0, 0, 0));
        dbg.execute(admin, new String[]{"ai", "state", "Wave2Bot"});
        assertTrue(adminMsgs.stream().anyMatch(s -> s.contains("Active Task:") && s.contains("GATHER_WOOL")),
                "ai state output must display Active Task details");

        // #10 & #11: Config diagnostics (retired Gemini model, blank model, empty active-worlds) + require-loaded-chunks + ReloadCommand
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "AIzaWave2RegressionDummyKey"
                  model: "gemini-2.0-flash"
                worlds:
                  active-worlds: ["nether_only"]
                  world-blacklist: ["nether_only"]
                  require-loaded-chunks: false
                """);
        config.reload();
        assertFalse(config.isRequireLoadedChunks());
        List<String> diags = config.collectDiagnostics();
        assertTrue(diags.stream().anyMatch(d -> d.contains("gemini-2.0-flash")),
                "Diagnostics must flag retired Gemini model");
        assertTrue(diags.stream().anyMatch(d -> d.contains("active-worlds")),
                "Diagnostics must flag empty effective active-worlds pool");

        // LoadedChunkSafeLocator respects require-loaded-chunks=false when loaded chunks empty
        World wNoChunks = mock(World.class);
        when(wNoChunks.getName()).thenReturn("world_unloaded");
        when(wNoChunks.getEnvironment()).thenReturn(World.Environment.NORMAL);
        when(wNoChunks.getMinHeight()).thenReturn(0);
        when(wNoChunks.getMaxHeight()).thenReturn(256);
        LoadedChunkSafeLocator.WorldAccess waUnloaded = mock(LoadedChunkSafeLocator.WorldAccess.class);
        when(waUnloaded.getLoadedChunks(wNoChunks)).thenReturn(List.of());
        when(waUnloaded.isChunkLoaded(any(), anyInt(), anyInt())).thenReturn(false);
        when(waUnloaded.getEnvironment(wNoChunks)).thenReturn(World.Environment.NORMAL);
        when(waUnloaded.getMinHeight(wNoChunks)).thenReturn(0);
        when(waUnloaded.getMaxHeight(wNoChunks)).thenReturn(256);
        when(waUnloaded.getSpawnLocation(wNoChunks)).thenReturn(new Location(wNoChunks, 0, 65, 0));
        when(waUnloaded.getBlockType(eq(wNoChunks), anyInt(), anyInt(), anyInt(), eq(false))).thenAnswer(inv -> {
            int y = inv.getArgument(2);
            return y <= 63 ? Material.STONE : Material.AIR;
        });
        LoadedChunkSafeLocator permissiveLocator = new LoadedChunkSafeLocator(config, waUnloaded, id -> false, logger, new Random(1L));
        assertTrue(permissiveLocator.findSafeLocation(wNoChunks).isPresent(),
                "require-loaded-chunks=false should permit fallback probe when loaded chunks are empty");

        // ReloadCommand reports AiBehaviorConfig.collectDiagnostics()
        List<LogRecord> reloadLogs = new ArrayList<>();
        Logger reloadLogger = Logger.getLogger("Wave2ReloadLogger-" + UUID.randomUUID());
        reloadLogger.setUseParentHandlers(false);
        reloadLogger.addHandler(new Handler() {
            @Override public void publish(LogRecord r) { reloadLogs.add(r); }
            @Override public void flush() {}
            @Override public void close() {}
        });
        when(plugin.getLogger()).thenReturn(reloadLogger);
        when(plugin.getAiBehaviorConfig()).thenReturn(config);
        when(plugin.getAiConfig()).thenReturn(aiConfig);
        when(plugin.getBotLifecycleManager()).thenReturn(mock(BotLifecycleManager.class));
        when(plugin.getAiTrafficController()).thenReturn(mock(AiTrafficController.class));
        when(cm.getChatConfig()).thenReturn(new ChatConfig(new org.bukkit.configuration.file.YamlConfiguration()));
        when(cm.getBotWorldName()).thenReturn("botworld");
        when(mm.getMessage("system.reload-success")).thenReturn("[P] Reloaded!");

        CommandSender reloadSender = mock(Player.class);
        List<String> reloadMsgs = new ArrayList<>();
        doAnswer(inv -> { reloadMsgs.add(inv.getArgument(0)); return null; }).when(reloadSender).sendMessage(anyString());
        ReloadCommand reloadCmd = new ReloadCommand(plugin);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld("botworld")).thenReturn(mock(World.class));
            reloadCmd.execute(reloadSender, new String[]{});
        }
        assertTrue(reloadMsgs.stream().anyMatch(m -> m.contains("gemini-2.0-flash")),
                "ReloadCommand must forward AiBehaviorConfig diagnostics to non-console sender");
    }
}
