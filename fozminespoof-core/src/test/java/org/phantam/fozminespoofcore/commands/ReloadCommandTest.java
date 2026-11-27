package org.phantam.fozminespoofcore.commands;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.ChatScheduler;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.chat.ai.AiPersonalityManager;
import org.phantam.fozminespoofcore.chat.ai.AiTrafficController;
import org.phantam.fozminespoofcore.commands.subcommands.ReloadCommand;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.config.MessageManager;
import org.phantam.fozminespoofcore.listener.ChatTabCompleteListener;
import org.phantam.fozminespoofcore.manager.AiHelperBotManager;
import org.phantam.fozminespoofcore.manager.BotLifecycleManager;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ReloadCommandTest {

    private MockedStatic<Bukkit> bukkitMock;
    private FozmineSpoofCore plugin;
    private ConfigManager configManager;
    private MessageManager messageManager;
    private ChatConfig chatConfig;
    private AiConfig aiConfig;
    private AiPersonalityManager personalityManager;
    private AiChatProcessor aiChatProcessor;
    private AiTrafficController aiTrafficController;
    private ChatScheduler chatScheduler;
    private FakePlayerManager fakePlayerManager;
    private BotLifecycleManager lifecycleManager;
    private AiHelperBotManager helperBotManager;
    private ChatTabCompleteListener tabListener;
    private List<LogRecord> logRecords;

    @BeforeEach
    void setUp() {
        logRecords = new ArrayList<>();
        Logger testLogger = Logger.getLogger("ReloadCommandTest-" + UUID.randomUUID());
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
        configManager = mock(ConfigManager.class);
        messageManager = mock(MessageManager.class);
        chatConfig = mock(ChatConfig.class);
        aiConfig = mock(AiConfig.class);
        personalityManager = mock(AiPersonalityManager.class);
        aiChatProcessor = mock(AiChatProcessor.class);
        aiTrafficController = mock(AiTrafficController.class);
        chatScheduler = mock(ChatScheduler.class);
        fakePlayerManager = mock(FakePlayerManager.class);
        lifecycleManager = mock(BotLifecycleManager.class);
        helperBotManager = mock(AiHelperBotManager.class);
        tabListener = mock(ChatTabCompleteListener.class);

        when(plugin.getLogger()).thenReturn(testLogger);
        when(plugin.getConfigManager()).thenReturn(configManager);
        when(plugin.getAiConfig()).thenReturn(aiConfig);
        when(plugin.getAiPersonalityManager()).thenReturn(personalityManager);
        when(plugin.getAiChatProcessor()).thenReturn(aiChatProcessor);
        when(plugin.getAiTrafficController()).thenReturn(aiTrafficController);
        when(plugin.getChatScheduler()).thenReturn(chatScheduler);
        when(plugin.getFakePlayerManager()).thenReturn(fakePlayerManager);
        when(plugin.getBotLifecycleManager()).thenReturn(lifecycleManager);
        when(plugin.getAiHelperBotManager()).thenReturn(helperBotManager);
        when(plugin.getChatTabCompleteListener()).thenReturn(tabListener);

        when(configManager.getMessages()).thenReturn(messageManager);
        when(configManager.getBotWorldName()).thenReturn("botworld");
        when(configManager.getChatConfig()).thenReturn(chatConfig);
        when(messageManager.getOnlyMessage("system.prefix")).thenReturn("[Prefix] ");
        when(messageManager.getMessage("system.reload-success")).thenReturn("[Prefix] Reloaded!");

        when(chatConfig.isEnabled()).thenReturn(true);
        when(chatConfig.isAiMode()).thenReturn(false);
        when(chatConfig.getMode()).thenReturn("normal");

        World botWorld = mock(World.class);
        bukkitMock = Mockito.mockStatic(Bukkit.class);
        bukkitMock.when(() -> Bukkit.getWorld("botworld")).thenReturn(botWorld);
    }

    @AfterEach
    void tearDown() {
        if (bukkitMock != null) {
            bukkitMock.close();
        }
    }

    @Test
    @DisplayName("ReloadCommand defers updateHelperBot + tab sync to reloadSystem callback, resets AI runtime state, and echoes diagnostics to player")
    void testReloadDefersHelperBotAndEchoesDiagnosticsToPlayer() {
        List<Runnable> postCacheCallbacks = new ArrayList<>();
        doAnswer(inv -> {
            postCacheCallbacks.add(inv.getArgument(0));
            return null;
        }).when(fakePlayerManager).reloadSystem(any(Runnable.class));

        when(aiConfig.collectDiagnostics()).thenReturn(List.of(
                "chats/ai-chat-bot.yml has AI settings configured, but mode is normal."
        ));

        Player playerSender = mock(Player.class);
        when(playerSender.getName()).thenReturn("AdminPlayer");
        List<String> sentMessages = new ArrayList<>();
        doAnswer(inv -> {
            sentMessages.add(inv.getArgument(0));
            return null;
        }).when(playerSender).sendMessage(anyString());

        new ReloadCommand(plugin).execute(playerSender, new String[]{"reload"});

        verify(aiConfig).reload();
        verify(personalityManager).reload();
        InOrder resetOrder = inOrder(aiTrafficController, aiChatProcessor);
        resetOrder.verify(aiTrafficController).reset();
        resetOrder.verify(aiChatProcessor).resetRuntimeState();
        verify(chatScheduler).stop();
        verify(chatScheduler).start(chatConfig);
        verify(lifecycleManager).reload();
        verify(plugin).syncProxyTaskState();

        // Helper bot must NOT be reconciled until reloadSystem finishes caching
        verify(helperBotManager, never()).updateHelperBot();
        verify(tabListener, never()).syncChatCompletionsForAllPlayers();
        assertEquals(1, postCacheCallbacks.size());

        // Execute post-cache callback
        postCacheCallbacks.get(0).run();
        verify(helperBotManager).updateHelperBot();
        verify(tabListener).syncChatCompletionsForAllPlayers();

        // Diagnostics logged as WARNING and echoed to player sender
        assertTrue(logRecords.stream().anyMatch(r -> r.getLevel() == Level.WARNING
                && r.getMessage().contains("mode is normal")));
        assertTrue(sentMessages.stream().anyMatch(m -> m.contains("Chat mode:")));
        assertTrue(sentMessages.stream().anyMatch(m -> m.contains("mode is normal")));
    }

    @Test
    @DisplayName("ReloadCommand logs AI warnings once for ConsoleCommandSender without duplicate echo")
    void testConsoleSenderDoesNotGetDuplicateWarningEcho() {
        when(chatConfig.isAiMode()).thenReturn(true);
        when(aiConfig.getModelProvider()).thenReturn("GEMINI");
        when(aiConfig.getActiveModelName()).thenReturn("gemini-2.5-flash");
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("FozmineBot");
        when(aiConfig.collectDiagnostics()).thenReturn(List.of("Missing API key warning"));

        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        when(console.getName()).thenReturn("CONSOLE");
        List<String> sentMessages = new ArrayList<>();
        doAnswer(inv -> {
            sentMessages.add(inv.getArgument(0));
            return null;
        }).when(console).sendMessage(anyString());

        new ReloadCommand(plugin).execute(console, new String[]{"reload"});

        assertTrue(logRecords.stream().anyMatch(r -> r.getLevel() == Level.WARNING
                && r.getMessage().contains("Missing API key warning")));
        assertFalse(sentMessages.stream().anyMatch(m -> m.contains("Missing API key warning")),
                "ConsoleCommandSender should not receive duplicate sendMessage echo of logger WARNING");
        assertTrue(sentMessages.stream().anyMatch(m -> m.contains("GEMINI") && m.contains("gemini-2.5-flash")));
    }
}
