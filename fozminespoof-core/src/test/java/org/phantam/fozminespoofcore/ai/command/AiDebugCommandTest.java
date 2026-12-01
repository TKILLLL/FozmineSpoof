package org.phantam.fozminespoofcore.ai.command;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.AiBehaviorManager;
import org.phantam.fozminespoofcore.ai.client.MultiBotAiDispatcher;
import org.phantam.fozminespoofcore.ai.client.ProfileLearnerService;
import org.phantam.fozminespoofcore.ai.collector.LocalBehaviorBank;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.executor.equipment.BotEquipmentManager;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.plan.BotGoalPlan;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;
import org.phantam.fozminespoofcore.ai.plan.GoalType;
import org.phantam.fozminespoofcore.ai.world.BotWorldDistributor;
import org.phantam.fozminespoofcore.ai.world.StaggeredWorldPlacementQueue;
import org.phantam.fozminespoofcore.chat.ai.AiPersonalityManager;
import org.phantam.fozminespoofcore.chat.ai.AiTrafficController;
import org.phantam.fozminespoofcore.chat.ai.BehaviorTraitProfile;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.config.MessageManager;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class AiDebugCommandTest {

    @TempDir
    Path tempDir;

    private FozmineSpoofCore plugin;
    private AiBehaviorManager manager;
    private AiBehaviorConfig config;
    private LocalBehaviorBank bank;
    private ProfileLearnerService learner;
    private MultiBotAiDispatcher dispatcher;
    private BotActionExecutor executor;
    private FakePlayerManager fakePlayerManager;
    private BotWorldDistributor worldDistributor;
    private StaggeredWorldPlacementQueue placementQueue;
    private BotEquipmentManager equipmentManager;
    private AiTrafficController trafficController;
    private AiPersonalityManager personalityManager;
    private AiDebugCommand command;

    @BeforeEach
    void setUp() throws Exception {
        DebugLogger.setDebugEnabled(false);
        Logger logger = Logger.getLogger("AiDebugCommandTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);

        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: false
                api:
                  provider: "GEMINI"
                  api-key: "AIzaSecretNeverExposeInCommand"
                  model: "gemini-2.5-flash-lite"
                """);

        plugin = mock(FozmineSpoofCore.class);
        ConfigManager configManager = mock(ConfigManager.class);
        MessageManager messageManager = mock(MessageManager.class);
        YamlConfiguration chatYaml = new YamlConfiguration();
        chatYaml.set("chat-system.translation-target", "auto");
        chatYaml.set("chat-system.fallback-language", "en");
        ChatConfig chatConfig = new ChatConfig(chatYaml);
        when(messageManager.getOnlyMessage("system.prefix")).thenReturn("[Prefix] ");
        when(messageManager.getMessage("system.only-player")).thenReturn("[Prefix] Players only!");
        when(configManager.getMessages()).thenReturn(messageManager);
        when(configManager.getChatConfig()).thenReturn(chatConfig);
        when(plugin.getConfigManager()).thenReturn(configManager);

        config = new AiBehaviorConfig(tempDir.toFile(), logger, null);
        bank = new LocalBehaviorBank(config, logger);
        learner = mock(ProfileLearnerService.class);
        dispatcher = mock(MultiBotAiDispatcher.class);
        executor = mock(BotActionExecutor.class);
        fakePlayerManager = mock(FakePlayerManager.class);
        worldDistributor = mock(BotWorldDistributor.class);
        placementQueue = mock(StaggeredWorldPlacementQueue.class);
        equipmentManager = mock(BotEquipmentManager.class);
        trafficController = mock(AiTrafficController.class);
        personalityManager = mock(AiPersonalityManager.class);

        when(worldDistributor.getEligibleWorldNames()).thenReturn(List.of("world", "world_nether"));
        when(placementQueue.getPendingCount()).thenReturn(1);
        when(placementQueue.getPlacedCount()).thenReturn(4L);

        manager = mock(AiBehaviorManager.class);
        when(manager.getConfig()).thenReturn(config);
        when(manager.getBank()).thenReturn(bank);
        when(manager.getLearner()).thenReturn(learner);
        when(manager.getDispatcher()).thenReturn(dispatcher);
        when(manager.getExecutor()).thenReturn(executor);
        when(manager.getWorldDistributor()).thenReturn(worldDistributor);
        when(manager.getPlacementQueue()).thenReturn(placementQueue);
        when(manager.getEquipmentManager()).thenReturn(equipmentManager);
        when(manager.getOnlineActiveBots()).thenReturn(List.of());
        when(learner.getCurrentProfile()).thenReturn(ServerBehaviorProfile.coldStartDefault());

        when(plugin.getAiBehaviorManager()).thenReturn(manager);
        when(plugin.getFakePlayerManager()).thenReturn(fakePlayerManager);
        when(plugin.getAiTrafficController()).thenReturn(trafficController);
        when(plugin.getAiPersonalityManager()).thenReturn(personalityManager);

        command = new AiDebugCommand(plugin);
    }

    @AfterEach
    void tearDown() {
        DebugLogger.setDebugEnabled(false);
    }

    @Test
    @DisplayName("Metadata matches SubCommand contract")
    void testMetadata() {
        assertEquals("ai", command.getName());
        assertEquals("fozminespoof.admin", command.getPermission());
        assertTrue(command.getSyntax().contains("<status|profile|learn|dispatch|state|summon|toggle|reload|save>"));
    }

    @Test
    @DisplayName("status, profile, toggle, reload, learn, dispatch, and save sub-actions invoke expected manager APIs")
    void testAdministrativeSubActions() {
        CommandSender sender = mock(CommandSender.class);
        List<String> messages = new ArrayList<>();
        doAnswer(inv -> {
            messages.add(inv.getArgument(0));
            return null;
        }).when(sender).sendMessage(anyString());

        DebugLogger.setDebugEnabled(true);
        when(manager.isRuntimeEnabled()).thenReturn(false);
        command.execute(sender, new String[]{"ai", "status"});
        assertTrue(messages.stream().anyMatch(m -> m.contains("AI Behavior Status")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("ai-config.yml") && m.contains("debug=ON")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("target=auto") && m.contains("fallback=en")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("eligibleWorlds=[world, world_nether]")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("pending=1") && m.contains("placed=4")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("Shared Traffic Limiter")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("SURVIVAL")));
        assertTrue(messages.stream().noneMatch(m -> m.contains("AIzaSecretNeverExposeInCommand")),
                "Status output must NEVER expose raw API keys");

        messages.clear();
        command.execute(sender, new String[]{"ai", "profile"});
        assertTrue(messages.stream().anyMatch(m -> m.contains("detected_gamemode_style")));

        command.execute(sender, new String[]{"ai", "toggle", "on"});
        verify(manager).setRuntimeEnabled(true);

        messages.clear();
        command.execute(sender, new String[]{"ai", "reload"});
        verify(manager).reload();
        assertTrue(messages.stream().anyMatch(m -> m.contains("Reloaded ai-config.yml")));

        when(learner.triggerLearnNowAsync()).thenReturn(CompletableFuture.completedFuture(ServerBehaviorProfile.coldStartDefault()));
        command.execute(sender, new String[]{"ai", "learn"});
        verify(learner).triggerLearnNowAsync();

        when(dispatcher.dispatchNowAsync()).thenReturn(CompletableFuture.completedFuture(new BatchDecisionResponse(List.of())));
        command.execute(sender, new String[]{"ai", "dispatch"});
        verify(dispatcher).dispatchNowAsync();

        when(manager.saveAllAsync()).thenReturn(CompletableFuture.completedFuture(true));
        command.execute(sender, new String[]{"ai", "save"});
        verify(manager).saveAllAsync();
    }

    @Test
    @DisplayName("state and summon resolve online bots, enforce player-only summon, and inspect/teleport")
    void testStateAndSummonAndTabComplete() {
        UUID botId = UUID.randomUUID();
        World survival = mock(World.class);
        when(survival.getName()).thenReturn("survival");
        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("AlexBot");
        when(bot.isOnline()).thenReturn(true);
        when(bot.getWorld()).thenReturn(survival);
        when(bot.getLocation()).thenReturn(new Location(survival, 12.5, 64.0, -8.5));
        when(bot.getHealth()).thenReturn(16.0);
        when(bot.getFoodLevel()).thenReturn(18);

        when(fakePlayerManager.getOnlineBotEntity("AlexBot")).thenReturn(bot);
        when(executor.getCurrentStrategicState(botId)).thenReturn(StrategicState.WANDER);
        when(executor.getCurrentReflexState(botId)).thenReturn(ReflexState.STEP_JUMP);
        when(executor.isActionCompleted(botId)).thenReturn(false);
        when(manager.isMortalMode(botId)).thenReturn(true);
        when(manager.buildBotContext(bot)).thenReturn(new ContextVector(0.8, 0.9, 0.5, 0.5, 0.0, 0.33));
        when(equipmentManager.summarizeEquipped(bot)).thenReturn("weapon=IRON_SWORD, armor=2/4, offhand=SHIELD");
        when(personalityManager.getProfile(botId, "AlexBot"))
                .thenReturn(new AiPersonalityManager.BotProfile("diamond miner", "lowercase casual", "mining"));
        when(personalityManager.getBehaviorTraitProfile(botId, "AlexBot"))
                .thenReturn(BehaviorTraitProfile.fromArchetype("diamond miner", "lowercase casual"));

        CommandSender console = mock(CommandSender.class);
        List<String> consoleMsgs = new ArrayList<>();
        doAnswer(inv -> {
            consoleMsgs.add(inv.getArgument(0));
            return null;
        }).when(console).sendMessage(anyString());

        command.execute(console, new String[]{"ai", "state", "AlexBot"});
        assertTrue(consoleMsgs.stream().anyMatch(m -> m.contains("survival") && m.contains("MORTAL")));
        assertTrue(consoleMsgs.stream().anyMatch(m -> m.contains("16.0/20.0 HP") && m.contains("18/20 food")));
        assertTrue(consoleMsgs.stream().anyMatch(m -> m.contains("WANDER")));
        assertTrue(consoleMsgs.stream().anyMatch(m -> m.contains("STEP_JUMP")));
        assertTrue(consoleMsgs.stream().anyMatch(m -> m.contains("diamond miner") && m.contains("lowercase casual")));
        assertTrue(consoleMsgs.stream().anyMatch(m -> m.contains("weapon=IRON_SWORD, armor=2/4, offhand=SHIELD")));

        consoleMsgs.clear();
        command.execute(console, new String[]{"ai", "summon", "AlexBot"});
        assertTrue(consoleMsgs.stream().anyMatch(m -> m.contains("Players only")));
        verify(bot, never()).teleport(any(Location.class));

        Player admin = mock(Player.class);
        World world = mock(World.class);
        Location adminLoc = new Location(world, 10, 65, -20);
        when(admin.getLocation()).thenReturn(adminLoc);

        command.execute(admin, new String[]{"ai", "summon", "AlexBot"});
        verify(bot).teleport(adminLoc);
        verify(dispatcher).markDirty(bot, "SUMMONED");

        // Tab completion
        FakePlayerData botData = new FakePlayerData.Builder().name("AlexBot").uuid(botId).world("world").active(true).build();
        when(fakePlayerManager.getOnlineBotsData()).thenReturn(List.of(botData));

        assertEquals(List.of("status", "state", "summon", "save"), command.tabComplete(admin, new String[]{"ai", "s"}));
        assertEquals(List.of("AlexBot"), command.tabComplete(admin, new String[]{"ai", "state", "al"}));
        assertEquals(List.of("on"), command.tabComplete(admin, new String[]{"ai", "toggle", "o"}).subList(0, 1));
    }

    @Test
    @DisplayName("state prints vertical physics, active/none goal, queued steps, and episodic memory")
    void testStateDisplaysPhysicsGoalSequenceAndMemory() {
        UUID botId = UUID.randomUUID();
        World survival = mock(World.class);
        when(survival.getName()).thenReturn("survival");
        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("BuilderBot");
        when(bot.isOnline()).thenReturn(true);
        when(bot.getWorld()).thenReturn(survival);
        when(bot.getLocation()).thenReturn(new Location(survival, 4.0, 65.5, 9.0));
        when(bot.getHealth()).thenReturn(20.0);
        when(bot.getFoodLevel()).thenReturn(20);

        when(fakePlayerManager.getOnlineBotEntity("BuilderBot")).thenReturn(bot);
        when(executor.getCurrentStrategicState(botId)).thenReturn(StrategicState.BUILD);
        when(executor.getCurrentReflexState(botId)).thenReturn(ReflexState.NONE);
        when(executor.isActionCompleted(botId)).thenReturn(false);
        when(executor.isBotOnGround(botId)).thenReturn(false);
        when(executor.getBotVerticalVelocity(botId)).thenReturn(-0.240);
        when(executor.isBotAirborne(botId)).thenReturn(true);
        when(manager.buildBotContext(bot)).thenReturn(new ContextVector(1.0, 1.0, 1.0, 0.0, 0.0, 0.0));
        when(equipmentManager.summarizeEquipped(bot)).thenReturn("empty");

        BotPlanController planController = new BotPlanController(config);
        when(manager.getPlanController()).thenReturn(planController);

        CommandSender console = mock(CommandSender.class);
        List<String> msgs = new ArrayList<>();
        doAnswer(inv -> {
            msgs.add(inv.getArgument(0));
            return null;
        }).when(console).sendMessage(anyString());

        // Case 1: No active goal, 0 steps, empty memory
        command.execute(console, new String[]{"ai", "state", "BuilderBot"});
        assertTrue(msgs.stream().anyMatch(m -> m.contains("onGround=false") && m.contains("vy=-0.240") && m.contains("airborne=true")));
        assertTrue(msgs.stream().anyMatch(m -> m.contains("Plan Goal:") && m.contains("none")));
        assertTrue(msgs.stream().anyMatch(m -> m.contains("Queued Steps:") && m.contains("0")));
        assertTrue(msgs.stream().anyMatch(m -> m.contains("Action Memory:") && m.contains("empty")));

        // Case 2: Active goal with progress + collaborator, queued steps, and recorded memory
        BotGoalPlan plan = planController.startGoal(botId, GoalType.BUILD_SHELTER, "tiny_shelter");
        plan.setPhase(BotGoalPlan.Phase.BUILDING);
        plan.markBlockCompleted(0, false);
        plan.markBlockCompleted(1, true);
        planController.enqueueSequence(botId, List.of(
                new BatchDecisionResponse.PlannedStep(StrategicState.LOOK_AROUND, null, null, null, null, null, 20, "inspect"),
                new BatchDecisionResponse.PlannedStep(StrategicState.WANDER, null, null, null, null, null, 40, "patrol")
        ), true);
        planController.recordActionOutcome(botId, "MINE", "stone", "ok");

        msgs.clear();
        command.execute(console, new String[]{"ai", "state", "BuilderBot"});
        assertTrue(msgs.stream().anyMatch(m -> m.contains("BUILD_SHELTER")
                && m.contains("phase=BUILDING")
                && m.contains("blueprint=tiny_shelter")
                && m.contains("progress=2/" + plan.totalBlockCount())
                && m.contains("collab=1")));
        assertTrue(msgs.stream().anyMatch(m -> m.contains("Queued Steps:") && m.contains("2")));
        assertTrue(msgs.stream().anyMatch(m -> m.contains("Action Memory:") && m.contains("MINE(stone)->ok")));
    }
}
