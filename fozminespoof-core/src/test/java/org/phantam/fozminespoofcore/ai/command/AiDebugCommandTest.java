package org.phantam.fozminespoofcore.ai.command;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.AiBehaviorManager;
import org.phantam.fozminespoofcore.ai.client.MultiBotAiDispatcher;
import org.phantam.fozminespoofcore.ai.client.ProfileLearnerService;
import org.phantam.fozminespoofcore.ai.collector.LocalBehaviorBank;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.config.MessageManager;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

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
    private AiDebugCommand command;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("AiDebugCommandTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);

        plugin = mock(FozmineSpoofCore.class);
        ConfigManager configManager = mock(ConfigManager.class);
        MessageManager messageManager = mock(MessageManager.class);
        when(messageManager.getOnlyMessage("system.prefix")).thenReturn("[Prefix] ");
        when(messageManager.getMessage("system.only-player")).thenReturn("[Prefix] Players only!");
        when(configManager.getMessages()).thenReturn(messageManager);
        when(plugin.getConfigManager()).thenReturn(configManager);

        config = new AiBehaviorConfig(tempDir.toFile(), logger, null);
        bank = new LocalBehaviorBank(config, logger);
        learner = mock(ProfileLearnerService.class);
        dispatcher = mock(MultiBotAiDispatcher.class);
        executor = mock(BotActionExecutor.class);
        fakePlayerManager = mock(FakePlayerManager.class);

        manager = mock(AiBehaviorManager.class);
        when(manager.getConfig()).thenReturn(config);
        when(manager.getBank()).thenReturn(bank);
        when(manager.getLearner()).thenReturn(learner);
        when(manager.getDispatcher()).thenReturn(dispatcher);
        when(manager.getExecutor()).thenReturn(executor);
        when(manager.getOnlineActiveBots()).thenReturn(List.of());
        when(learner.getCurrentProfile()).thenReturn(ServerBehaviorProfile.coldStartDefault());

        when(plugin.getAiBehaviorManager()).thenReturn(manager);
        when(plugin.getFakePlayerManager()).thenReturn(fakePlayerManager);

        command = new AiDebugCommand(plugin);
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

        when(manager.isRuntimeEnabled()).thenReturn(false);
        command.execute(sender, new String[]{"ai", "status"});
        assertTrue(messages.stream().anyMatch(m -> m.contains("AI Behavior Status")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("SURVIVAL")));

        messages.clear();
        command.execute(sender, new String[]{"ai", "profile"});
        assertTrue(messages.stream().anyMatch(m -> m.contains("detected_gamemode_style")));

        command.execute(sender, new String[]{"ai", "toggle", "on"});
        verify(manager).setRuntimeEnabled(true);

        command.execute(sender, new String[]{"ai", "reload"});
        verify(manager).reload();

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
        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("AlexBot");
        when(bot.isOnline()).thenReturn(true);

        when(fakePlayerManager.getOnlineBotEntity("AlexBot")).thenReturn(bot);
        when(executor.getCurrentStrategicState(botId)).thenReturn(StrategicState.WANDER);
        when(executor.getCurrentReflexState(botId)).thenReturn(ReflexState.STEP_JUMP);
        when(executor.isActionCompleted(botId)).thenReturn(false);
        when(manager.buildBotContext(bot)).thenReturn(new ContextVector(0.8, 0.9, 0.5, 0.5, 0.0, 0.33));

        CommandSender console = mock(CommandSender.class);
        List<String> consoleMsgs = new ArrayList<>();
        doAnswer(inv -> {
            consoleMsgs.add(inv.getArgument(0));
            return null;
        }).when(console).sendMessage(anyString());

        command.execute(console, new String[]{"ai", "state", "AlexBot"});
        assertTrue(consoleMsgs.stream().anyMatch(m -> m.contains("WANDER")));
        assertTrue(consoleMsgs.stream().anyMatch(m -> m.contains("STEP_JUMP")));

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
}
