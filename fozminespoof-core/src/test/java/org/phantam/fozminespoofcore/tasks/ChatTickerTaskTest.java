package org.phantam.fozminespoofcore.tasks;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.BotChatProcessor;
import org.phantam.fozminespoofcore.chat.BotSelector;
import org.phantam.fozminespoofcore.chat.ChatScheduler;
import org.phantam.fozminespoofcore.chat.MessageLoader;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;
import org.phantam.fozminespoofcore.utils.Range;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ChatTickerTaskTest {

    private MockedStatic<Bukkit> bukkitMock;
    private FozmineSpoofCore plugin;
    private ChatConfig chatConfig;
    private AiConfig aiConfig;
    private FakePlayerManager fakePlayerManager;
    private BotSelector botSelector;
    private BotChatProcessor botChatProcessor;
    private MessageLoader messageLoader;
    private ChatScheduler scheduler;
    private AiChatProcessor aiChatProcessor;
    private List<LogRecord> logRecords;

    @BeforeEach
    void setUp() {
        logRecords = new ArrayList<>();
        Logger testLogger = Logger.getLogger("ChatTickerTaskTest-" + UUID.randomUUID());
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
        chatConfig = mock(ChatConfig.class);
        aiConfig = mock(AiConfig.class);
        fakePlayerManager = mock(FakePlayerManager.class);
        botSelector = mock(BotSelector.class);
        botChatProcessor = mock(BotChatProcessor.class);
        messageLoader = mock(MessageLoader.class);
        scheduler = mock(ChatScheduler.class);
        aiChatProcessor = mock(AiChatProcessor.class);

        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(testLogger);
        when(plugin.getFakePlayerManager()).thenReturn(fakePlayerManager);
        when(plugin.getAiConfig()).thenReturn(aiConfig);
        when(plugin.getAiChatProcessor()).thenReturn(aiChatProcessor);

        when(chatConfig.isEnabled()).thenReturn(true);
        when(chatConfig.getMode()).thenReturn("ai");
        when(chatConfig.getMinRealPlayers()).thenReturn(1);

        when(aiConfig.isEnabled()).thenReturn(true);
        when(aiConfig.isAiToAiEnabled()).thenReturn(true);
        when(aiConfig.isInActiveHours()).thenReturn(true);
        when(aiConfig.getAiToAiInitiateChance()).thenReturn(1.0);
        when(aiConfig.isAiHelpEnabled()).thenReturn(true);
        when(aiConfig.getAiHelpBotName()).thenReturn("FozmineBot");

        bukkitMock = Mockito.mockStatic(Bukkit.class);
    }

    @AfterEach
    void tearDown() {
        if (bukkitMock != null) {
            bukkitMock.close();
        }
    }

    private Player mockPlayer(String name, boolean isBot) {
        Player p = mock(Player.class);
        when(p.getName()).thenReturn(name);
        when(p.getUniqueId()).thenReturn(UUID.randomUUID());
        when(fakePlayerManager.isBotOnline(name)).thenReturn(isBot);
        return p;
    }

    @Test
    @DisplayName("AI-to-AI cycle invokes triggerAiToAiConversations() when real players >= threshold and reschedules")
    void testAiToAiTriggersConversationDirector() {
        Player realPlayer = mockPlayer("RealUser", false);
        Player helpBot = mockPlayer("FozmineBot", true);
        Player botA = mockPlayer("BotAlpha", true);
        Player botB = mockPlayer("BotBeta", true);

        bukkitMock.when(Bukkit::getOnlinePlayers).thenAnswer(inv -> List.of(realPlayer, helpBot, botA, botB));

        ChatTickerTask task = new ChatTickerTask(plugin, chatConfig, botSelector, botChatProcessor, messageLoader, scheduler);
        task.run();

        verify(aiChatProcessor).triggerAiToAiConversations();
        verify(scheduler).scheduleNextCycle();
    }

    @Test
    @DisplayName("AI-to-AI cycle skips when real player count is below min-real-players")
    void testAiToAiSkipsWithoutRealPlayers() {
        Player botA = mockPlayer("BotAlpha", true);
        Player botB = mockPlayer("BotBeta", true);

        bukkitMock.when(Bukkit::getOnlinePlayers).thenAnswer(inv -> List.of(botA, botB));

        ChatTickerTask task = new ChatTickerTask(plugin, chatConfig, botSelector, botChatProcessor, messageLoader, scheduler);
        task.run();

        verify(aiChatProcessor, never()).triggerAiToAiConversations();
        verify(scheduler).scheduleNextCycle();
    }

    @Test
    @DisplayName("AI-to-AI cycle skips when ai-to-ai is disabled, outside active hours, or initiate-chance is 0")
    void testAiToAiRespectsDisabledActiveHoursAndChance() {
        Player realPlayer = mockPlayer("RealUser", false);
        bukkitMock.when(Bukkit::getOnlinePlayers).thenAnswer(inv -> List.of(realPlayer));

        when(aiConfig.isAiToAiEnabled()).thenReturn(false);
        new ChatTickerTask(plugin, chatConfig, botSelector, botChatProcessor, messageLoader, scheduler).run();

        when(aiConfig.isAiToAiEnabled()).thenReturn(true);
        when(aiConfig.isInActiveHours()).thenReturn(false);
        new ChatTickerTask(plugin, chatConfig, botSelector, botChatProcessor, messageLoader, scheduler).run();

        when(aiConfig.isInActiveHours()).thenReturn(true);
        when(aiConfig.getAiToAiInitiateChance()).thenReturn(0.0);
        new ChatTickerTask(plugin, chatConfig, botSelector, botChatProcessor, messageLoader, scheduler).run();

        verify(aiChatProcessor, never()).triggerAiToAiConversations();
        verify(scheduler, times(3)).scheduleNextCycle();
    }

    @Test
    @DisplayName("Unexpected exception inside cycle is caught, logged as WARNING, and still reschedules next cycle")
    void testExceptionStillReschedulesLoop() {
        Player realPlayer = mockPlayer("RealUser", false);
        bukkitMock.when(Bukkit::getOnlinePlayers).thenAnswer(inv -> List.of(realPlayer));
        doThrow(new IllegalStateException("simulated failure")).when(aiChatProcessor).triggerAiToAiConversations();

        ChatTickerTask task = new ChatTickerTask(plugin, chatConfig, botSelector, botChatProcessor, messageLoader, scheduler);
        assertDoesNotThrow(task::run);

        verify(scheduler).scheduleNextCycle();
        assertTrue(logRecords.stream().anyMatch(r -> r.getLevel() == Level.WARNING
                && r.getMessage().contains("simulated failure")));
    }

    @Test
    @DisplayName("ChatScheduler uses ai-to-ai interval-seconds in AI mode and interval-minutes in normal mode")
    void testChatSchedulerUsesAiIntervalSecondsInAiMode() {
        BukkitScheduler bukkitScheduler = mock(BukkitScheduler.class);
        BukkitTask bukkitTask = mock(BukkitTask.class);
        bukkitMock.when(Bukkit::getScheduler).thenReturn(bukkitScheduler);
        when(bukkitScheduler.runTaskLater(eq(plugin), any(Runnable.class), anyLong())).thenReturn(bukkitTask);

        ConfigManager configManager = mock(ConfigManager.class);
        ChatScheduler realScheduler = new ChatScheduler(plugin, fakePlayerManager, messageLoader, configManager);

        // AI mode -> uses aiConfig.getAiToAiIntervalSeconds() (45-90s => 900-1800 ticks)
        when(chatConfig.isAiMode()).thenReturn(true);
        when(aiConfig.getAiToAiIntervalSeconds()).thenReturn(new Range(45.0, 90.0));
        when(chatConfig.getRandomIntervalTicks()).thenReturn(12_000L);

        realScheduler.start(chatConfig);

        ArgumentCaptor<Long> aiDelayCaptor = ArgumentCaptor.forClass(Long.class);
        verify(bukkitScheduler).runTaskLater(eq(plugin), any(Runnable.class), aiDelayCaptor.capture());
        long aiDelay = aiDelayCaptor.getValue();
        assertTrue(aiDelay >= 900L && aiDelay <= 1800L,
                "AI mode delay should come from ai-to-ai interval-seconds (900-1800 ticks), got " + aiDelay);

        // Normal mode -> uses chatConfig.getRandomIntervalTicks()
        reset(bukkitScheduler);
        when(bukkitScheduler.runTaskLater(eq(plugin), any(Runnable.class), anyLong())).thenReturn(bukkitTask);
        when(chatConfig.isAiMode()).thenReturn(false);
        when(chatConfig.getRandomIntervalTicks()).thenReturn(12_000L);

        realScheduler.start(chatConfig);

        ArgumentCaptor<Long> normalDelayCaptor = ArgumentCaptor.forClass(Long.class);
        verify(bukkitScheduler).runTaskLater(eq(plugin), any(Runnable.class), normalDelayCaptor.capture());
        assertEquals(12_000L, normalDelayCaptor.getValue());
    }
}
