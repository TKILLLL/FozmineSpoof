package org.phantam.fozminespoofcore.ai;

import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
import org.phantam.fozminespoofcore.ai.model.ContextVector;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiBehaviorManagerTest {

    @TempDir
    Path tempDir;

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
        Path cfgFile = tempDir.resolve("ai-behavior.yml");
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
                collector:
                  data-directory: "data"
                executor:
                  active-worlds: %s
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
}
