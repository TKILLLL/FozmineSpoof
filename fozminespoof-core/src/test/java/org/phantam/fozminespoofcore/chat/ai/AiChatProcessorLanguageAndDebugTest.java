package org.phantam.fozminespoofcore.chat.ai;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.chat.TranslatorService;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiChatProcessorLanguageAndDebugTest {

    private static AiConfig mockActiveAiConfig() {
        AiConfig config = mock(AiConfig.class);
        when(config.isEnabled()).thenReturn(true);
        when(config.isInActiveHours()).thenReturn(true);
        when(config.isPlayerToAiEnabled()).thenReturn(true);
        when(config.isAiHelpEnabled()).thenReturn(true);
        when(config.getAiHelpBotName()).thenReturn("FozmineBot");
        when(config.getAiHelpTagPrefix()).thenReturn("@");
        when(config.getAiHelpResponseChance()).thenReturn(1.0);
        when(config.getDirectMentionResponseChance()).thenReturn(1.0);
        when(config.getMaxInputLength()).thenReturn(200);
        when(config.isAbortApiOnViolation()).thenReturn(false);
        when(config.getMessageCoalesceMs()).thenReturn(0L);
        when(config.isAnswerInSameWorld()).thenReturn(false);
        when(config.getMaxHearingDistance()).thenReturn(-1);
        when(config.getMaxHistoryTurns()).thenReturn(6);
        when(config.getConversationExpiryMs()).thenReturn(60_000L);
        when(config.getRateLimitMaxPerMin()).thenReturn(0);
        when(config.getLanguageHint(anyString())).thenAnswer(inv -> AiLanguageService.defaultSlangHint(inv.getArgument(0)));
        when(config.getSystemRule()).thenReturn("You are {listener} chatting with {sender}.");
        when(config.getAiHelpServerPrompt()).thenReturn("Support {listener} for {sender}: {server.knowledge-base}");
        when(config.getFormattedServerKnowledgeBase()).thenReturn("- store: https://store.fozmine.net");
        when(config.isBlockCodeBlocks()).thenReturn(true);
        when(config.getBlockSensitiveWords()).thenReturn(List.of("as an ai", "gemini", "openai"));
        when(config.isDisableSanitizationForHelp()).thenReturn(true);
        when(config.getNonAsciiHandling()).thenReturn("auto-detect");
        when(config.isOverrideBySpeakingStyle()).thenReturn(true);
        when(config.getTypingDelayTicks()).thenReturn(1L);
        when(config.getTimeoutMessage()).thenReturn("");
        when(config.getChatFormatMethod()).thenReturn("custom");
        when(config.getChatFormat()).thenReturn("{bot}: {message}");
        when(config.getPmIncomingFormat()).thenReturn("[{bot} -> me] {message}");
        when(config.getApiKey()).thenReturn("AIzaSyFakeSecretKey123456789");
        return config;
    }

    @Test
    @DisplayName("Dual-mode language enforcement translates mismatched LLM outputs across player, PM, help, general, and bot2bot modes")
    void testDualModeLanguageEnforcementAndDebugTracing() {
        Logger logger = Logger.getLogger("AiLangDebugTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        List<String> logs = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record != null && record.getMessage() != null) {
                    logs.add(record.getMessage());
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        logger.addHandler(handler);

        boolean prevDebug = DebugLogger.isDebugEnabled();
        DebugLogger.setDebugEnabled(true);

        YamlConfiguration chatYaml = new YamlConfiguration();
        chatYaml.set("chat-system.translation-target", "vi");
        chatYaml.set("chat-system.fallback-language", "en");
        chatYaml.set("chat-system.translation-provider", "google");
        ChatConfig fixedViConfig = new ChatConfig(chatYaml);

        TranslatorService translator = mock(TranslatorService.class);
        when(translator.translate(contains("diamonds"), eq("vi"), eq("google"), eq("")))
                .thenReturn("minh dang di dao kim cuong ne");
        when(translator.translate(contains("store"), eq("vi"), eq("google"), eq("")))
                .thenReturn("ban vao store.fozmine.net nha");
        when(translator.translate(contains("nether"), eq("vi"), eq("google"), eq("")))
                .thenReturn("minh dang xay cong nether ne");

        AiLanguageService languageService = new AiLanguageService(fixedViConfig, translator, logger);

        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(logger);

        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(plugin.getFakePlayerManager()).thenReturn(fpm);

        Player sender = mock(Player.class);
        when(sender.getUniqueId()).thenReturn(UUID.randomUUID());
        when(sender.getName()).thenReturn("RealUser");
        when(sender.isOnline()).thenReturn(true);

        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(UUID.randomUUID());
        when(bot.getName()).thenReturn("SteveBot");
        when(bot.isOnline()).thenReturn(true);
        when(fpm.isBotOnline("SteveBot")).thenReturn(true);
        when(fpm.getOnlineBotEntity("SteveBot")).thenReturn(bot);

        Player helpBot = mock(Player.class);
        when(helpBot.getUniqueId()).thenReturn(UUID.randomUUID());
        when(helpBot.getName()).thenReturn("FozmineBot");
        when(helpBot.isOnline()).thenReturn(true);
        when(fpm.isBotOnline("FozmineBot")).thenReturn(true);
        when(fpm.getOnlineBotEntity("FozmineBot")).thenReturn(helpBot);

        AiPersonalityManager pm = new AiPersonalityManager(
                null, logger, List.of("obsessive diamond hunter"), List.of("never uses any capital letters"));
        AiProviderService provider = mock(AiProviderService.class);

        // LLM mistakenly replies in English even though fixed targetLang is "vi"
        when(provider.fetchAiResponseAsync(any(), any(), any(), eq("hello there")))
                .thenReturn(CompletableFuture.completedFuture("going to find diamonds now"));
        when(provider.fetchAiResponseAsync(any(), any(), any(), eq("where is shop")))
                .thenReturn(CompletableFuture.completedFuture("check the store website for items"));

        AiConfig aiConfig = mockActiveAiConfig();
        AiChatProcessor processor = new AiChatProcessor(
                plugin, aiConfig, pm, provider, null, null, languageService, null, false);

        try (MockedStatic<Bukkit> bukkitMock = Mockito.mockStatic(Bukkit.class)) {
            BukkitScheduler scheduler = mock(BukkitScheduler.class);
            bukkitMock.when(Bukkit::getScheduler).thenReturn(scheduler);
            when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), anyLong())).thenAnswer(inv -> {
                Runnable r = inv.getArgument(1);
                r.run();
                return null;
            });

            // 1. CHAT_PLAYER (fixed vi, English player input -> English LLM reply translated to Vietnamese!)
            processor.processPlayerToAiChatAsync(sender, bot, "hello there", false, false);
            bukkitMock.verify(() -> Bukkit.broadcastMessage(contains("minh dang di dao kim cuong ne")), times(1));

            // 2. Echo-chamber anti-repetition blocks duplicate reply from same bot before broadcast
            processor.processPlayerToAiChatAsync(sender, bot, "hello there", false, false);
            bukkitMock.verify(() -> Bukkit.broadcastMessage(contains("minh dang di dao kim cuong ne")), times(1));

            // 3. CHAT_PM
            when(provider.fetchAiResponseAsync(any(), any(), any(), eq("pm hello")))
                    .thenReturn(CompletableFuture.completedFuture("minh dang o spawn ne ban"));
            processor.processPlayerToAiChatAsync(sender, bot, "pm hello", false, true);
            verify(sender, times(1)).sendMessage(contains("minh dang o spawn ne ban"));

            // 4. CHAT_HELP
            processor.processPlayerToAiChatAsync(sender, helpBot, "@FozmineBot where is shop", true, false);
            bukkitMock.verify(() -> Bukkit.broadcastMessage(contains("ban vao store.fozmine.net nha")), times(1));

            // 5. CHAT_GENERAL & CHAT_BOT2BOT scripted lines enforce target language + anti-repetition
            List<AiChatProcessor.ScriptedLine> generalLines = processor.prepareValidatedScriptedLines(
                    List.of(
                            new AiChatProcessor.ScriptedLine("SteveBot", "anyone going to build the nether portal", 3),
                            new AiChatProcessor.ScriptedLine("AlexBot", "anyone going to build the nether portal", 4)
                    ),
                    "vi",
                    AiDebugTracer.Category.CHAT_GENERAL
            );
            assertEquals(1, generalLines.size(), "Duplicate second line should be blocked by anti-repetition");
            assertEquals("minh dang xay cong nether ne", generalLines.get(0).message());

            List<AiChatProcessor.ScriptedLine> bot2botLines = processor.prepareValidatedScriptedLines(
                    List.of(new AiChatProcessor.ScriptedLine("AlexBot", "check the store later", 3)),
                    "vi",
                    AiDebugTracer.Category.CHAT_BOT2BOT
            );
            assertEquals(1, bot2botLines.size());
            assertEquals("ban vao store.fozmine.net nha", bot2botLines.get(0).message());

            assertTrue(logs.stream().anyMatch(m -> m.contains("[AI-LANG]")));
            assertTrue(logs.stream().anyMatch(m -> m.contains("[AI-CHAT_PLAYER]")));
            assertTrue(logs.stream().anyMatch(m -> m.contains("[AI-CHAT_PM]")));
            assertTrue(logs.stream().anyMatch(m -> m.contains("[AI-CHAT_HELP]")));
            assertTrue(logs.stream().anyMatch(m -> m.contains("[AI-CHAT_GENERAL]")));
            assertTrue(logs.stream().anyMatch(m -> m.contains("[AI-CHAT_BOT2BOT]")));
            assertTrue(logs.stream().anyMatch(m -> m.contains("Anti-repetition blocked")));
            assertTrue(logs.stream().noneMatch(m -> m.contains("AIzaSyFakeSecretKey123456789")),
                    "API key must NEVER appear in debug logs");
        } finally {
            processor.shutdown();
            DebugLogger.setDebugEnabled(prevDebug);
            logger.removeHandler(handler);
        }
    }

    @Test
    @DisplayName("Auto-mode preserves Vietnamese LLM replies on explicit switch & context fallback, includes persona balance rule, and resolves AI-LANG once in dispatchBehaviorChat")
    void testAutoFallbackPreservationPersonaBalanceAndSingleBehaviorResolution() {
        Logger logger = Logger.getLogger("AiAutoFallbackTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        List<String> logs = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record != null && record.getMessage() != null) {
                    logs.add(record.getMessage());
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        logger.addHandler(handler);

        boolean prevDebug = DebugLogger.isDebugEnabled();
        DebugLogger.setDebugEnabled(true);

        YamlConfiguration autoYaml = new YamlConfiguration();
        autoYaml.set("chat-system.translation-target", "auto");
        autoYaml.set("chat-system.fallback-language", "en");
        autoYaml.set("chat-system.translation-provider", "google");
        ChatConfig autoConfig = new ChatConfig(autoYaml);

        TranslatorService translator = mock(TranslatorService.class);
        when(translator.translate(anyString(), anyString(), anyString(), anyString()))
                .thenReturn("back-translated-should-not-happen");

        AiLanguageService languageService = new AiLanguageService(autoConfig, translator, logger);

        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(logger);

        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(plugin.getFakePlayerManager()).thenReturn(fpm);

        ServerContextTracker tracker = new ServerContextTracker(plugin, System::currentTimeMillis);
        tracker.recordChat("T_KILL", false, "hello everyone");
        assertEquals("en", tracker.getSnapshot().inferredLanguage());

        Player sender = mock(Player.class);
        when(sender.getUniqueId()).thenReturn(UUID.randomUUID());
        when(sender.getName()).thenReturn("T_KILL");
        when(sender.isOnline()).thenReturn(true);

        Player bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(UUID.randomUUID());
        when(bot.getName()).thenReturn("Bes_");
        when(bot.isOnline()).thenReturn(true);
        when(fpm.isBotOnline("Bes_")).thenReturn(true);
        when(fpm.getOnlineBotEntity("Bes_")).thenReturn(bot);

        AiPersonalityManager pm = new AiPersonalityManager(
                null, logger, List.of("chill builder"), List.of("never uses any capital letters"));
        AiProviderService provider = mock(AiProviderService.class);
        when(provider.fetchAiResponseAsync(any(), any(), any(), eq("noi tieng viett di")))
                .thenReturn(CompletableFuture.completedFuture("ok minh noi tieng viet ne nha"));
        when(provider.fetchAiResponseAsync(any(), any(), any(), eq("haha")))
                .thenReturn(CompletableFuture.completedFuture("vui qua di thoi ban oi"));

        AiConfig aiConfig = mockActiveAiConfig();
        AiChatProcessor processor = new AiChatProcessor(
                plugin, aiConfig, pm, provider, null, tracker, languageService, null, false);

        try (MockedStatic<Bukkit> bukkitMock = Mockito.mockStatic(Bukkit.class)) {
            BukkitScheduler scheduler = mock(BukkitScheduler.class);
            bukkitMock.when(Bukkit::getScheduler).thenReturn(scheduler);
            when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), anyLong())).thenAnswer(inv -> {
                Runnable r = inv.getArgument(1);
                r.run();
                return null;
            });

            // 1. Explicit switch "noi tieng viett di" overrides prior "en" context -> preserves Vietnamese
            processor.processPlayerToAiChatAsync(sender, bot, "noi tieng viett di", false, false);
            bukkitMock.verify(() -> Bukkit.broadcastMessage(contains("ok minh noi tieng viet ne nha")), times(1));

            // 2. Ambiguous "haha" under CONTEXT_FALLBACK("en") preserves Vietnamese LLM output without back-translation
            processor.processPlayerToAiChatAsync(sender, bot, "haha", false, false);
            bukkitMock.verify(() -> Bukkit.broadcastMessage(contains("vui qua di thoi ban oi")), times(1));
            verifyNoInteractions(translator);
            assertTrue(logs.stream().anyMatch(m -> m.contains("Skipped back-translation in auto-fallback mode")));

            // 3. Prompt builder via processor includes anti-hobby-repetition directive
            String directPrompt = processor.buildPlayerToAiSystemPrompt(
                    "Bes_", "T_KILL",
                    new AiLanguageService.LanguageResolution("en", AiLanguageService.ResolutionConfidence.CONTEXT_FALLBACK),
                    "", false, false);
            assertTrue(directPrompt.contains("Do NOT bring up your job/hobby"));
            assertTrue(directPrompt.contains(AiPromptBuilder.AUTO_LANGUAGE_FALLBACK_NOTE));

            // 4. dispatchBehaviorChat emits only ONE [AI-LANG] resolution trace and does not back-translate
            logs.clear();
            assertTrue(processor.dispatchBehaviorChat(bot, "dang dao khoang ne"));
            long langResolveLogs = logs.stream()
                    .filter(m -> m.contains("[AI-LANG]") && m.contains("Resolved"))
                    .count();
            assertEquals(1L, langResolveLogs, "dispatchBehaviorChat must resolve target language only once");
            bukkitMock.verify(() -> Bukkit.broadcastMessage(contains("dang dao khoang ne")), times(1));
            verifyNoInteractions(translator);
        } finally {
            processor.shutdown();
            DebugLogger.setDebugEnabled(prevDebug);
            logger.removeHandler(handler);
        }
    }

    @Test
    @DisplayName("Private messages bypass global anti-repetition and invoke pmReplyCallback while public chat still blocks duplicates")
    void testPrivateMessageBypassesAntiRepetitionAndInvokesCallback() {
        Logger logger = Logger.getLogger("AiPmAntiRepTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);

        AiConfig aiConfig = mockActiveAiConfig();
        AiPersonalityManager pm = new AiPersonalityManager(
                null, logger, List.of("chill miner"), List.of("never uses any capital letters"));
        AiProviderService provider = mock(AiProviderService.class);

        String sharedLine = "yo whats up bro";
        when(provider.fetchAiResponseAsync(any(), any(), any(), eq("public ping")))
                .thenReturn(CompletableFuture.completedFuture(sharedLine));
        when(provider.fetchAiResponseAsync(any(), any(), any(), eq("pm ping")))
                .thenReturn(CompletableFuture.completedFuture(sharedLine));

        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(logger);

        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(plugin.getFakePlayerManager()).thenReturn(fpm);

        UUID senderUuid = UUID.randomUUID();
        Player sender = mock(Player.class);
        when(sender.getUniqueId()).thenReturn(senderUuid);
        when(sender.getName()).thenReturn("T_KILL");
        when(sender.isOnline()).thenReturn(true);

        Player otherBot = mock(Player.class);
        when(otherBot.getUniqueId()).thenReturn(UUID.randomUUID());
        when(otherBot.getName()).thenReturn("OtherBot");
        when(otherBot.isOnline()).thenReturn(true);
        when(fpm.isBotOnline("OtherBot")).thenReturn(true);
        when(fpm.getOnlineBotEntity("OtherBot")).thenReturn(otherBot);

        Player scar = mock(Player.class);
        when(scar.getUniqueId()).thenReturn(UUID.randomUUID());
        when(scar.getName()).thenReturn("Scar");
        when(scar.isOnline()).thenReturn(true);
        when(fpm.isBotOnline("Scar")).thenReturn(true);
        when(fpm.getOnlineBotEntity("Scar")).thenReturn(scar);

        AiChatProcessor processor = new AiChatProcessor(
                plugin, aiConfig, pm, provider, null, null, null, null, false);
        AtomicReference<UUID> callbackUuid = new AtomicReference<>();
        AtomicReference<String> callbackBot = new AtomicReference<>();
        processor.setPmReplyCallback((uuid, botName) -> {
            callbackUuid.set(uuid);
            callbackBot.set(botName);
        });

        try (MockedStatic<Bukkit> bukkitMock = Mockito.mockStatic(Bukkit.class)) {
            BukkitScheduler scheduler = mock(BukkitScheduler.class);
            bukkitMock.when(Bukkit::getScheduler).thenReturn(scheduler);
            when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), anyLong())).thenAnswer(inv -> {
                Runnable r = inv.getArgument(1);
                r.run();
                return null;
            });

            // 1. OtherBot says "yo whats up bro" in public chat -> recorded in antiRepetitionMemory
            processor.processPlayerToAiChatAsync(sender, otherBot, "public ping", false, false);
            bukkitMock.verify(() -> Bukkit.broadcastMessage(contains(sharedLine)), times(1));

            // 2. Scar says exact same line in public chat -> STILL blocked by anti-repetition
            processor.processPlayerToAiChatAsync(sender, scar, "public ping", false, false);
            bukkitMock.verify(() -> Bukkit.broadcastMessage(contains(sharedLine)), times(1));

            // 3. Scar says exact same line in 1-on-1 PM -> NOT blocked, delivered to sender, callback fires!
            processor.processPlayerToAiChatAsync(sender, scar, "pm ping", false, true);
            verify(sender, times(1)).sendMessage(contains(sharedLine));
            assertEquals(senderUuid, callbackUuid.get());
            assertEquals("Scar", callbackBot.get());
        } finally {
            processor.shutdown();
        }
    }
}
