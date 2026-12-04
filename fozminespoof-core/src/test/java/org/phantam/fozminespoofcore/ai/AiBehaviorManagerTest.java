package org.phantam.fozminespoofcore.ai;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.client.AiApiClient;
import org.phantam.fozminespoofcore.ai.client.MultiBotAiDispatcher;
import org.phantam.fozminespoofcore.ai.client.ProfileLearnerService;
import org.phantam.fozminespoofcore.ai.collector.LocalBehaviorBank;
import org.phantam.fozminespoofcore.ai.collector.PlayerBehaviorCollector;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.executor.BotReflexMonitor;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.plan.BotGoalPlan;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;
import org.phantam.fozminespoofcore.ai.plan.GoalType;
import org.phantam.fozminespoofcore.ai.plan.StructureBlueprint;
import org.phantam.fozminespoofcore.ai.world.BotSurvivalLifecycleHandler;
import org.phantam.fozminespoofcore.ai.world.BotWorldDistributor;
import org.phantam.fozminespoofcore.ai.world.LoadedChunkSafeLocator;
import org.phantam.fozminespoofcore.ai.world.StaggeredWorldPlacementQueue;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.chat.ai.AiLanguageService;
import org.phantam.fozminespoofcore.chat.ai.AiPersonalityManager;
import org.phantam.fozminespoofcore.chat.ai.ServerContextTracker;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.listener.BotJoinQuitListener;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiBehaviorManagerTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        DebugLogger.setDebugEnabled(false);
    }

    private Logger silentLogger() {
        Logger logger = Logger.getLogger("AiBehaviorManagerTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        return logger;
    }

    private AiBehaviorManager createManager(boolean enabledInConfig,
                                            List<String> activeWorlds,
                                            List<Player> onlineBots,
                                            PlayerBehaviorCollector collector,
                                            ProfileLearnerService learner,
                                            MultiBotAiDispatcher dispatcher,
                                            BotMotionHumanizer humanizer,
                                            BotActionExecutor executor,
                                            BotReflexMonitor reflexMonitor,
                                            AiApiClient apiClient) throws Exception {
        Path cfgFile = tempDir.resolve("ai-config.yml");
        StringBuilder worldsYaml = new StringBuilder();
        if (activeWorlds == null || activeWorlds.isEmpty()) {
            worldsYaml.append("[]");
        } else {
            worldsYaml.append("\n");
            for (String w : activeWorlds) {
                worldsYaml.append("    - \"").append(w).append("\"\n");
            }
        }
        Files.writeString(cfgFile, """
                enabled: %s
                worlds:
                  active-worlds: %s
                collector:
                  data-directory: "data"
                """.formatted(enabledInConfig, worldsYaml.toString()));

        Logger logger = silentLogger();
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), logger, null);
        LocalBehaviorBank bank = new LocalBehaviorBank(config, logger);

        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.isEnabled()).thenReturn(false);

        return new AiBehaviorManager(
                plugin,
                config,
                bank,
                collector,
                apiClient,
                learner,
                dispatcher,
                humanizer,
                executor,
                reflexMonitor,
                () -> onlineBots
        );
    }

    @Test
    @DisplayName("start() respects enabled=false default, setRuntimeEnabled(true) starts subsystems, and reload() syncs with YAML")
    void testLifecycleStartToggleAndReload() throws Exception {
        PlayerBehaviorCollector collector = mock(PlayerBehaviorCollector.class);
        ProfileLearnerService learner = mock(ProfileLearnerService.class);
        MultiBotAiDispatcher dispatcher = mock(MultiBotAiDispatcher.class);
        BotMotionHumanizer humanizer = mock(BotMotionHumanizer.class);
        BotActionExecutor executor = mock(BotActionExecutor.class);
        BotReflexMonitor reflexMonitor = mock(BotReflexMonitor.class);
        AiApiClient apiClient = mock(AiApiClient.class);

        AiBehaviorManager manager = createManager(false, List.of(), List.of(),
                collector, learner, dispatcher, humanizer, executor, reflexMonitor, apiClient);

        manager.start();
        assertFalse(manager.isRuntimeEnabled());
        assertFalse(manager.isStarted());
        verify(collector, never()).start();
        verify(learner, never()).start();
        verify(dispatcher, never()).start();

        // Runtime toggle ON enables config + starts subsystems
        manager.setRuntimeEnabled(true);
        assertTrue(manager.isRuntimeEnabled());
        assertTrue(manager.getConfig().isEnabled());
        assertTrue(manager.isStarted());
        verify(collector, times(1)).start();
        verify(learner, times(1)).start();
        verify(dispatcher, times(1)).start();

        // Reload with enabled: false on disk stops subsystems
        manager.reload();
        assertFalse(manager.isRuntimeEnabled());
        assertFalse(manager.isStarted());
        verify(collector, times(1)).stop();
        verify(learner, times(1)).stop();
        verify(dispatcher, times(1)).stop();
    }

    @Test
    @DisplayName("Wave 4 lifecycle toggles mortal mode, distributes bots on enable, and returns bots to botworld on disable")
    void testWave4WorldDistributionMortalModeAndSpawnHooks() throws Exception {
        Path cfgFile = tempDir.resolve("ai-config.yml");
        Files.writeString(cfgFile, """
                enabled: false
                worlds:
                  auto-distribute: true
                  rebalance-on-reload: true
                survival:
                  god-mode: false
                """);

        Logger logger = silentLogger();
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), logger);
        LocalBehaviorBank bank = new LocalBehaviorBank(config, logger);

        UUID botId = UUID.randomUUID();
        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("SurvivalBot");
        when(bot.isOnline()).thenReturn(true);

        PlayerBehaviorCollector collector = mock(PlayerBehaviorCollector.class);
        ProfileLearnerService learner = mock(ProfileLearnerService.class);
        MultiBotAiDispatcher dispatcher = mock(MultiBotAiDispatcher.class);
        BotMotionHumanizer humanizer = mock(BotMotionHumanizer.class);
        BotActionExecutor executor = mock(BotActionExecutor.class);
        BotReflexMonitor reflexMonitor = mock(BotReflexMonitor.class);
        AiApiClient apiClient = mock(AiApiClient.class);
        LoadedChunkSafeLocator locator = mock(LoadedChunkSafeLocator.class);
        StaggeredWorldPlacementQueue placementQueue = mock(StaggeredWorldPlacementQueue.class);
        BotWorldDistributor distributor = mock(BotWorldDistributor.class);
        BotSurvivalLifecycleHandler survivalHandler = mock(BotSurvivalLifecycleHandler.class);
        AiPersonalityManager personalityManager = new AiPersonalityManager(
                tempDir.toFile(), logger, List.of("diamond miner"), List.of("lowercase casual"));
        AiLanguageService languageService = mock(AiLanguageService.class);
        AiChatProcessor chatProcessor = mock(AiChatProcessor.class);

        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.isEnabled()).thenReturn(false);

        AiBehaviorManager manager = new AiBehaviorManager(
                plugin,
                config,
                bank,
                collector,
                apiClient,
                learner,
                dispatcher,
                humanizer,
                executor,
                reflexMonitor,
                locator,
                placementQueue,
                distributor,
                survivalHandler,
                personalityManager,
                languageService,
                chatProcessor,
                () -> List.of(bot)
        );

        // Toggle ON -> assigns persona, applies survival mode, distributes bots
        manager.setRuntimeEnabled(true);
        assertTrue(personalityManager.hasProfile(botId, "SurvivalBot"));
        verify(survivalHandler).applySurvivalMode(bot);
        verify(distributor).distributeOnlineBots(argThat(c -> c.size() == 1 && c.contains(bot)));

        // New bot spawn while active -> persona + survival + placement + dirty
        UUID spawnedId = UUID.randomUUID();
        Player spawned = mock(Player.class);
        when(spawned.getUniqueId()).thenReturn(spawnedId);
        when(spawned.getName()).thenReturn("NewBot");
        manager.onBotSpawn(spawned);
        assertTrue(personalityManager.hasProfile(spawnedId, "NewBot"));
        verify(survivalHandler).applySurvivalMode(spawned);
        verify(distributor).enqueueBotPlacement(spawned);
        verify(dispatcher).markDirty(spawned, "SPAWN");

        // Toggle OFF -> stops subsystems and returns bots to botworld
        manager.setRuntimeEnabled(false);
        verify(distributor).stop();
        verify(distributor).returnBotsToBotWorld(argThat(c -> c.size() == 1 && c.contains(bot)));
    }

    @Test
    @DisplayName("Behavior chat enforces target language via AiLanguageService and delegates to AiChatProcessor")
    void testBehaviorChatLanguageEnforcementAndLiveSituation() throws Exception {
        Path cfgFile = tempDir.resolve("ai-config.yml");
        Files.writeString(cfgFile, """
                enabled: true
                chat-integration:
                  allow-behavior-chat: true
                  delegate-to-chat-engine: true
                """);
        Logger logger = silentLogger();
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), logger);
        LocalBehaviorBank bank = new LocalBehaviorBank(config, logger);

        UUID botId = UUID.randomUUID();
        World world = mock(World.class);
        when(world.getName()).thenReturn("survival");
        when(world.getTime()).thenReturn(6000L);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(false);

        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("MinerBot");
        when(bot.isOnline()).thenReturn(true);
        when(bot.getWorld()).thenReturn(world);
        when(bot.getLocation()).thenReturn(new Location(world, 10, 64, 10));
        when(bot.getHealth()).thenReturn(18.0);
        when(bot.getFoodLevel()).thenReturn(17);
        PlayerInventory inv = mock(PlayerInventory.class);
        when(inv.getItemInMainHand()).thenReturn(new org.bukkit.inventory.ItemStack(Material.IRON_PICKAXE));
        when(bot.getInventory()).thenReturn(inv);

        ServerContextTracker tracker = mock(ServerContextTracker.class);
        when(tracker.getSnapshot()).thenReturn(new ServerContextTracker.ServerContextSnapshot(
                0L, "survival", "Noon", "Clear", 2, 1, List.of("MinerBot"), List.of(), List.of(), "vi"));

        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.isEnabled()).thenReturn(false);
        when(plugin.getServerContextTracker()).thenReturn(tracker);

        AiLanguageService languageService = mock(AiLanguageService.class);
        when(languageService.resolveTargetLanguageDetailed(isNull(), eq("vi")))
                .thenReturn(new AiLanguageService.LanguageResolution("vi", AiLanguageService.ResolutionConfidence.FIXED));
        when(languageService.ensureTargetLanguage(eq("going mining now"), any(AiLanguageService.LanguageResolution.class)))
                .thenReturn("di dao khoang ne");

        AiChatProcessor chatProcessor = mock(AiChatProcessor.class);
        when(chatProcessor.dispatchBehaviorChat(bot, "going mining now")).thenReturn(true);

        BotActionExecutor executor = mock(BotActionExecutor.class);
        when(executor.getCurrentStrategicState(botId)).thenReturn(StrategicState.MINE);

        AiPersonalityManager pm = new AiPersonalityManager(
                tempDir.toFile(), logger, List.of("caver"), List.of("casual"));

        AiBehaviorManager manager = new AiBehaviorManager(
                plugin,
                config,
                bank,
                mock(PlayerBehaviorCollector.class),
                mock(AiApiClient.class),
                mock(ProfileLearnerService.class),
                mock(MultiBotAiDispatcher.class),
                mock(BotMotionHumanizer.class),
                executor,
                mock(BotReflexMonitor.class),
                null, null, null, null,
                pm,
                languageService,
                chatProcessor,
                () -> List.of(bot)
        );

        assertTrue(manager.handleBehaviorChat(bot, "going mining now"));
        verify(languageService, never()).ensureTargetLanguage(anyString(), anyString());
        verify(chatProcessor).dispatchBehaviorChat(bot, "going mining now");

        // Live situation enrichment pulls world/health/held-item + strategic action
        AiPersonalityManager.BotProfile enriched = pm.getProfile(botId, "MinerBot");
        assertTrue(enriched.currentSituation().contains("World: survival"));
        assertTrue(enriched.currentSituation().contains("Action: MINE"));
    }

    @Test
    @DisplayName("tickActiveBots filters by active-worlds and evaluates reflexes before ticking executor")
    void testTickActiveBotsFiltersActiveWorldsAndOrdersReflexBeforeExecutor() throws Exception {
        PlayerBehaviorCollector collector = mock(PlayerBehaviorCollector.class);
        ProfileLearnerService learner = mock(ProfileLearnerService.class);
        MultiBotAiDispatcher dispatcher = mock(MultiBotAiDispatcher.class);
        BotMotionHumanizer humanizer = mock(BotMotionHumanizer.class);
        BotActionExecutor executor = mock(BotActionExecutor.class);
        BotReflexMonitor reflexMonitor = mock(BotReflexMonitor.class);
        AiApiClient apiClient = mock(AiApiClient.class);

        World survivalWorld = mock(World.class);
        when(survivalWorld.getName()).thenReturn("survival");
        World creativeWorld = mock(World.class);
        when(creativeWorld.getName()).thenReturn("creative");

        Player botInSurvival = mock(Player.class);
        when(botInSurvival.getWorld()).thenReturn(survivalWorld);
        Player botInCreative = mock(Player.class);
        when(botInCreative.getWorld()).thenReturn(creativeWorld);

        AiBehaviorManager manager = createManager(true, List.of("survival"),
                List.of(botInSurvival, botInCreative),
                collector, learner, dispatcher, humanizer, executor, reflexMonitor, apiClient);

        manager.tickActiveBots();

        var order = inOrder(reflexMonitor, executor);
        order.verify(reflexMonitor).evaluateAll(List.of(botInSurvival));
        order.verify(executor).tickAll(List.of(botInSurvival));
    }

    @Test
    @DisplayName("onBotDespawn and shutdown clean up per-bot and global resources properly")
    void testOnBotDespawnAndShutdown() throws Exception {
        PlayerBehaviorCollector collector = mock(PlayerBehaviorCollector.class);
        ProfileLearnerService learner = mock(ProfileLearnerService.class);
        MultiBotAiDispatcher dispatcher = mock(MultiBotAiDispatcher.class);
        BotMotionHumanizer humanizer = mock(BotMotionHumanizer.class);
        BotActionExecutor executor = mock(BotActionExecutor.class);
        BotReflexMonitor reflexMonitor = mock(BotReflexMonitor.class);
        AiApiClient apiClient = mock(AiApiClient.class);

        AiBehaviorManager manager = createManager(true, List.of(), List.of(),
                collector, learner, dispatcher, humanizer, executor, reflexMonitor, apiClient);

        UUID botId = UUID.randomUUID();
        manager.onBotDespawn(botId);
        verify(dispatcher).removeBot(botId);
        verify(executor).removeBot(botId);
        verify(reflexMonitor).removeBot(botId);
        verify(humanizer).removeBot(botId);

        manager.shutdown();
        verify(collector).flushBlockingOnShutdown();
        verify(learner).stop();
        verify(dispatcher).stop();
        verify(executor).clearAll();
        verify(reflexMonitor).clearAll();
        verify(humanizer).clear();
        verify(apiClient).shutdown();
        assertTrue(Files.exists(manager.getConfig().resolveDataDirectory().resolve("server_profile.json")));
    }

    @Test
    @DisplayName("buildBotContext clamps and builds ContextVector safely")
    void testBuildBotContext() throws Exception {
        PlayerBehaviorCollector collector = mock(PlayerBehaviorCollector.class);
        ProfileLearnerService learner = mock(ProfileLearnerService.class);
        MultiBotAiDispatcher dispatcher = mock(MultiBotAiDispatcher.class);
        BotMotionHumanizer humanizer = mock(BotMotionHumanizer.class);
        BotActionExecutor executor = mock(BotActionExecutor.class);
        BotReflexMonitor reflexMonitor = mock(BotReflexMonitor.class);
        AiApiClient apiClient = mock(AiApiClient.class);

        AiBehaviorManager manager = createManager(false, List.of(), List.of(),
                collector, learner, dispatcher, humanizer, executor, reflexMonitor, apiClient);

        Player bot = mock(Player.class);
        when(bot.getHealth()).thenReturn(10.0);
        when(bot.getFoodLevel()).thenReturn(15);

        ContextVector ctx = manager.buildBotContext(bot);
        assertEquals(0.5, ctx.getHealthRatio(), 1e-6);
        assertEquals(0.75, ctx.getFoodRatio(), 1e-6);
    }

    @Test
    @DisplayName("resolveLiveSituation uses main-thread cache on async threads without calling getNearbyEntities")
    void testResolveLiveSituationAsyncSafetyAndCaching() throws Exception {
        Path cfgFile = tempDir.resolve("ai-config.yml");
        Files.writeString(cfgFile, "enabled: true\n");
        Logger logger = silentLogger();
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), logger);
        LocalBehaviorBank bank = new LocalBehaviorBank(config, logger);

        UUID botId = UUID.randomUUID();
        World world = mock(World.class);
        when(world.getName()).thenReturn("survival");
        when(world.getTime()).thenReturn(6000L);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);

        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("MinerBot");
        when(bot.isOnline()).thenReturn(true);
        when(bot.getWorld()).thenReturn(world);
        when(bot.getLocation()).thenReturn(new Location(world, 10, 64, 10));
        when(bot.getHealth()).thenReturn(19.0);
        when(bot.getFoodLevel()).thenReturn(18);
        PlayerInventory inv = mock(PlayerInventory.class);
        when(inv.getItemInMainHand()).thenReturn(new org.bukkit.inventory.ItemStack(Material.DIAMOND_PICKAXE));
        when(bot.getInventory()).thenReturn(inv);
        when(bot.getNearbyEntities(anyDouble(), anyDouble(), anyDouble())).thenAnswer(invocation -> {
            assertTrue(Bukkit.isPrimaryThread(), "getNearbyEntities must NEVER be invoked off the primary thread");
            return List.of();
        });

        BotActionExecutor executor = mock(BotActionExecutor.class);
        when(executor.getCurrentStrategicState(botId)).thenReturn(StrategicState.MINE);

        AiPersonalityManager pm = new AiPersonalityManager(
                tempDir.toFile(), logger, List.of("caver"), List.of("casual"));

        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.isEnabled()).thenReturn(false);

        AiBehaviorManager manager = new AiBehaviorManager(
                plugin,
                config,
                bank,
                mock(PlayerBehaviorCollector.class),
                mock(AiApiClient.class),
                mock(ProfileLearnerService.class),
                mock(MultiBotAiDispatcher.class),
                mock(BotMotionHumanizer.class),
                executor,
                mock(BotReflexMonitor.class),
                null, null, null, null,
                pm,
                mock(AiLanguageService.class),
                mock(AiChatProcessor.class),
                () -> List.of(bot)
        );

        try (MockedStatic<Bukkit> bukkit = Mockito.mockStatic(Bukkit.class)) {
            Server server = mock(Server.class);
            bukkit.when(Bukkit::getServer).thenReturn(server);

            // 1. Uncached off-main thread returns null without touching getNearbyEntities
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(false);
            assertNull(manager.resolveLiveSituation(botId, "MinerBot"));
            verify(bot, never()).getNearbyEntities(anyDouble(), anyDouble(), anyDouble());

            // 2. Main-thread tick populates cache once and throttles for ~20 ticks
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            manager.tickActiveBots();
            manager.tickActiveBots();
            verify(bot, times(1)).getNearbyEntities(anyDouble(), anyDouble(), anyDouble());

            // 3. Off-main thread (and real async thread) reads cached live situation without calling getNearbyEntities
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(false);
            AiPersonalityManager.BotProfile offMainById = pm.getProfile(botId, "MinerBot");
            assertTrue(offMainById.currentSituation().contains("World: survival"));
            assertTrue(offMainById.currentSituation().contains("Action: MINE"));

            AiPersonalityManager.BotProfile asyncById = CompletableFuture.supplyAsync(
                    () -> pm.getProfile(botId, "MinerBot")).get();
            assertTrue(asyncById.currentSituation().contains("World: survival"));
            assertTrue(asyncById.currentSituation().contains("Action: MINE"));

            String asyncByName = CompletableFuture.supplyAsync(
                    () -> manager.resolveLiveSituation(null, "minerbot")).get();
            assertNotNull(asyncByName);
            assertTrue(asyncByName.contains("Action: MINE"));
            verify(bot, times(1)).getNearbyEntities(anyDouble(), anyDouble(), anyDouble());

            // 4. Despawn clears cached situation; off-main lookup returns null cleanly
            manager.onBotDespawn(botId);
            assertNull(manager.resolveLiveSituation(botId, "MinerBot"));
            verify(bot, times(1)).getNearbyEntities(anyDouble(), anyDouble(), anyDouble());
        }
    }

    @Test
    @DisplayName("Helper bot (FozmineBot) is excluded when exclude-helper-bot=true and included when false")
    void testHelperBotExclusion() throws Exception {
        Path cfgFile = tempDir.resolve("ai-config.yml");
        Files.writeString(cfgFile, """
                enabled: false
                survival:
                  god-mode: false
                  exclude-helper-bot: true
                """);

        Logger logger = silentLogger();
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), logger);
        LocalBehaviorBank bank = new LocalBehaviorBank(config, logger);

        AiConfig aiConfig = mock(AiConfig.class);
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("FozmineBot");

        ChatConfig chatConfig = mock(ChatConfig.class);
        when(chatConfig.isEnabled()).thenReturn(true);
        when(chatConfig.getMode()).thenReturn("ai");

        ConfigManager configManager = mock(ConfigManager.class);
        when(configManager.getChatConfig()).thenReturn(chatConfig);
        when(configManager.isJoinLeaveMessageEnable()).thenReturn(false);

        UUID normalId = UUID.randomUUID();
        Player normalBot = mock(Player.class);
        when(normalBot.getUniqueId()).thenReturn(normalId);
        when(normalBot.getName()).thenReturn("Alex");
        when(normalBot.isOnline()).thenReturn(true);

        UUID helperId = UUID.randomUUID();
        Player helperBot = mock(Player.class);
        when(helperBot.getUniqueId()).thenReturn(helperId);
        when(helperBot.getName()).thenReturn("FozmineBot");
        when(helperBot.isOnline()).thenReturn(true);

        MultiBotAiDispatcher dispatcher = mock(MultiBotAiDispatcher.class);
        BotActionExecutor executor = mock(BotActionExecutor.class);
        BotReflexMonitor reflexMonitor = mock(BotReflexMonitor.class);
        BotWorldDistributor distributor = mock(BotWorldDistributor.class);
        BotSurvivalLifecycleHandler survivalHandler = mock(BotSurvivalLifecycleHandler.class);
        AiPersonalityManager personalityManager = new AiPersonalityManager(
                tempDir.toFile(), logger, List.of("builder"), List.of("casual"));

        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.isEnabled()).thenReturn(false);
        when(plugin.getAiConfig()).thenReturn(aiConfig);
        when(plugin.getConfigManager()).thenReturn(configManager);
        when(plugin.getAiPersonalityManager()).thenReturn(personalityManager);

        AiBehaviorManager manager = new AiBehaviorManager(
                plugin,
                config,
                bank,
                mock(PlayerBehaviorCollector.class),
                mock(AiApiClient.class),
                mock(ProfileLearnerService.class),
                dispatcher,
                mock(BotMotionHumanizer.class),
                executor,
                reflexMonitor,
                mock(LoadedChunkSafeLocator.class),
                mock(StaggeredWorldPlacementQueue.class),
                distributor,
                survivalHandler,
                personalityManager,
                mock(AiLanguageService.class),
                mock(AiChatProcessor.class),
                () -> List.of(normalBot, helperBot)
        );
        when(plugin.getAiBehaviorManager()).thenReturn(manager);

        verify(dispatcher).setActiveBotsSupplier(any());

        // Start with exclude-helper-bot: true
        manager.setRuntimeEnabled(true);
        assertTrue(manager.isExcludedHelperBot(helperBot));
        assertFalse(manager.isExcludedHelperBot(normalBot));
        assertTrue(manager.isActiveBotUuid(normalId));
        assertFalse(manager.isActiveBotUuid(helperId));
        assertEquals(List.of(normalBot), manager.getOnlineActiveBots());

        verify(survivalHandler).applySurvivalMode(normalBot);
        verify(survivalHandler, never()).applySurvivalMode(helperBot);
        verify(distributor).distributeOnlineBots(argThat(c -> c.size() == 1 && c.contains(normalBot)));
        assertTrue(personalityManager.hasProfile(normalId, "Alex"));
        assertFalse(personalityManager.hasProfile(helperId, "FozmineBot"));

        // onBotSpawn & tickActiveBots skip helperBot
        manager.onBotSpawn(helperBot);
        verify(distributor, never()).enqueueBotPlacement(helperBot);
        verify(dispatcher, never()).markDirty(helperBot, "SPAWN");

        manager.tickActiveBots();
        verify(reflexMonitor).evaluateAll(List.of(normalBot));
        verify(executor).tickAll(List.of(normalBot));

        // BotJoinQuitListener skips random persona assignment and onBotSpawn for helperBot
        FozminespoofApi bridge = mock(FozminespoofApi.class);
        when(bridge.isFakePlayer(helperId)).thenReturn(true);
        when(plugin.getBridge()).thenReturn(bridge);
        BotJoinQuitListener listener = new BotJoinQuitListener(plugin);
        listener.onPlayerJoin(new PlayerJoinEvent(helperBot, "joined"));
        assertFalse(personalityManager.hasProfile(helperId, "FozmineBot"));

        // Reload with exclude-helper-bot: false -> helperBot is included
        Files.writeString(cfgFile, """
                enabled: true
                survival:
                  god-mode: false
                  exclude-helper-bot: false
                """);
        manager.reload();
        assertFalse(manager.isExcludedHelperBot(helperBot));
        assertTrue(manager.isActiveBotUuid(helperId));
        assertEquals(List.of(normalBot, helperBot), manager.getOnlineActiveBots());
        verify(survivalHandler).applySurvivalMode(helperBot);
    }

    @Test
    @DisplayName("applyReloadedConfig synchronizes runtime state without calling config.reload() twice")
    void testApplyReloadedConfigAvoidsDoubleConfigReload() throws Exception {
        Path cfgFile = tempDir.resolve("ai-config.yml");
        Files.writeString(cfgFile, "enabled: false\n");
        Logger logger = silentLogger();
        AiBehaviorConfig spyConfig = spy(new AiBehaviorConfig(tempDir.toFile(), logger));
        LocalBehaviorBank bank = new LocalBehaviorBank(spyConfig, logger);

        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.isEnabled()).thenReturn(false);

        PlayerBehaviorCollector collector = mock(PlayerBehaviorCollector.class);
        ProfileLearnerService learner = mock(ProfileLearnerService.class);
        MultiBotAiDispatcher dispatcher = mock(MultiBotAiDispatcher.class);

        AiBehaviorManager manager = new AiBehaviorManager(
                plugin,
                spyConfig,
                bank,
                collector,
                mock(AiApiClient.class),
                learner,
                dispatcher,
                mock(BotMotionHumanizer.class),
                mock(BotActionExecutor.class),
                mock(BotReflexMonitor.class),
                List::of
        );

        Files.writeString(cfgFile, "enabled: true\n");
        spyConfig.reload();
        clearInvocations(spyConfig);

        manager.applyReloadedConfig();
        verify(spyConfig, never()).reload();
        assertTrue(manager.isRuntimeEnabled());
        assertTrue(manager.isStarted());
        verify(collector).start();
        verify(learner).start();
        verify(dispatcher).start();
    }

    @Test
    @DisplayName("Wave 3 wires BotPlanController into executor & dispatcher and cleans up on despawn/shutdown")
    void testPlanControllerWiringAndCleanup() throws Exception {
        PlayerBehaviorCollector collector = mock(PlayerBehaviorCollector.class);
        ProfileLearnerService learner = mock(ProfileLearnerService.class);
        MultiBotAiDispatcher dispatcher = mock(MultiBotAiDispatcher.class);
        BotMotionHumanizer humanizer = mock(BotMotionHumanizer.class);
        BotActionExecutor executor = mock(BotActionExecutor.class);
        BotReflexMonitor reflexMonitor = mock(BotReflexMonitor.class);
        AiApiClient apiClient = mock(AiApiClient.class);

        AiBehaviorManager manager = createManager(true, List.of(), List.of(),
                collector, learner, dispatcher, humanizer, executor, reflexMonitor, apiClient);

        BotPlanController planController = manager.getPlanController();
        assertNotNull(planController);
        verify(executor).setPlanController(planController);
        verify(dispatcher).setPlanController(planController);

        UUID bot1 = UUID.randomUUID();
        planController.startGoal(bot1, GoalType.BUILD_SHELTER, "tiny_shelter");
        planController.enqueueSequence(bot1, List.of(
                new BatchDecisionResponse.PlannedStep(StrategicState.WANDER, null, null, null, null, null, 40, "roam")
        ), true);
        planController.recordActionOutcome(bot1, "MINE", "stone", "ok");
        assertTrue(planController.hasPendingWork(bot1));
        assertFalse(planController.formatMemoryForPrompt(bot1).isEmpty());

        manager.onBotDespawn(bot1);
        assertNull(planController.getActiveGoal(bot1));
        assertEquals(0, planController.getQueuedStepCount(bot1));
        assertEquals("", planController.formatMemoryForPrompt(bot1));

        UUID bot2 = UUID.randomUUID();
        planController.startGoal(bot2, GoalType.BUILD_HOUSE, "small_house");
        planController.enqueueSequence(bot2, List.of(
                new BatchDecisionResponse.PlannedStep(StrategicState.GATHER, null, null, null, null, null, 60, "wood")
        ), true);
        planController.recordActionOutcome(bot2, "GATHER", "oak_log", "ok");

        manager.shutdown();
        assertNull(planController.getActiveGoal(bot2));
        assertEquals(0, planController.getQueuedStepCount(bot2));
        assertEquals("", planController.formatMemoryForPrompt(bot2));
    }

    @Test
    @DisplayName("onCollaboratorBlockPlace skips bot-owned placements and credits real-player blocks inside active blueprint")
    void testCollaboratorBlockPlaceCreditsRealPlayerAndSkipsBots() throws Exception {
        UUID botId = UUID.randomUUID();
        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("BuilderBot");
        when(bot.isOnline()).thenReturn(true);

        UUID helperNpcId = UUID.randomUUID();
        Player helperNpc = mock(Player.class);
        when(helperNpc.getUniqueId()).thenReturn(helperNpcId);
        when(helperNpc.getName()).thenReturn("HelperNpc");
        when(helperNpc.hasMetadata("NPC")).thenReturn(true);

        UUID realPlayerId = UUID.randomUUID();
        Player realPlayer = mock(Player.class);
        when(realPlayer.getUniqueId()).thenReturn(realPlayerId);
        when(realPlayer.getName()).thenReturn("RealTeammate");
        when(realPlayer.hasMetadata("NPC")).thenReturn(false);

        PlayerBehaviorCollector collector = mock(PlayerBehaviorCollector.class);
        ProfileLearnerService learner = mock(ProfileLearnerService.class);
        MultiBotAiDispatcher dispatcher = mock(MultiBotAiDispatcher.class);
        BotMotionHumanizer humanizer = mock(BotMotionHumanizer.class);
        BotActionExecutor executor = mock(BotActionExecutor.class);
        BotReflexMonitor reflexMonitor = mock(BotReflexMonitor.class);
        AiApiClient apiClient = mock(AiApiClient.class);

        AiBehaviorManager manager = createManager(true, List.of("survival"), List.of(bot),
                collector, learner, dispatcher, humanizer, executor, reflexMonitor, apiClient);

        BotPlanController planController = manager.getPlanController();
        BotGoalPlan goal = planController.startGoal(botId, GoalType.BUILD_SHELTER, "tiny_shelter");
        goal.setAnchor("survival", 10, 64, 10);
        goal.setPhase(BotGoalPlan.Phase.BUILDING);
        StructureBlueprint.BlockRequirement firstReq = goal.nextPendingBlock();
        assertNotNull(firstReq);
        int wx = 10 + firstReq.dx();
        int wy = 64 + firstReq.dy();
        int wz = 10 + firstReq.dz();

        World world = mock(World.class);
        when(world.getName()).thenReturn("survival");
        Block placedBlock = mock(Block.class);
        when(placedBlock.getWorld()).thenReturn(world);
        when(placedBlock.getX()).thenReturn(wx);
        when(placedBlock.getY()).thenReturn(wy);
        when(placedBlock.getZ()).thenReturn(wz);
        when(placedBlock.getType()).thenReturn(Material.OAK_PLANKS);

        // Before start(): ignored
        BlockPlaceEvent realEvent = mock(BlockPlaceEvent.class);
        when(realEvent.getPlayer()).thenReturn(realPlayer);
        when(realEvent.getBlockPlaced()).thenReturn(placedBlock);
        manager.onCollaboratorBlockPlace(realEvent);
        assertEquals(0, goal.getCollaboratorBlocksDetected());

        // Start runtime
        manager.start();

        // Active bot placement -> ignored (no double-count)
        BlockPlaceEvent botEvent = mock(BlockPlaceEvent.class);
        when(botEvent.getPlayer()).thenReturn(bot);
        when(botEvent.getBlockPlaced()).thenReturn(placedBlock);
        manager.onCollaboratorBlockPlace(botEvent);
        assertEquals(0, goal.getCollaboratorBlocksDetected());
        assertFalse(goal.isIndexCompleted(0));

        // NPC-metadata bot placement -> ignored
        BlockPlaceEvent npcEvent = mock(BlockPlaceEvent.class);
        when(npcEvent.getPlayer()).thenReturn(helperNpc);
        when(npcEvent.getBlockPlaced()).thenReturn(placedBlock);
        manager.onCollaboratorBlockPlace(npcEvent);
        assertEquals(0, goal.getCollaboratorBlocksDetected());

        // Real player placement inside blueprint bounds -> credited!
        manager.onCollaboratorBlockPlace(realEvent);
        assertEquals(1, goal.getCollaboratorBlocksDetected());
        assertTrue(goal.isIndexCompleted(0));
        assertTrue(planController.formatMemoryForPrompt(botId).contains("COLLAB_BUILD(RealTeammate:OAK_PLANKS)"));
    }
}
