package org.phantam.fozminespoofcore.chat.ai;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Pure-JVM tests for {@link AiChatProcessor} static helpers, scripted dialogue parsing,
 * question classification, rolling sliding-window sessions, and message coalescing.
 */
class AiChatProcessorTest {

    // ---- Class initialisation (VIETNAMESE_UNACCENTED_KEYWORDS static set) ----

    @Test
    @DisplayName("AiChatProcessor class loads without IllegalArgumentException (no duplicate Set entries)")
    void testClassLoads() {
        assertDoesNotThrow(() -> Class.forName("org.phantam.fozminespoofcore.chat.ai.AiChatProcessor"));
    }

    // ---- sanitizeSingleLine ----

    @Test
    @DisplayName("sanitizeSingleLine: null returns null")
    void testSanitizeSingleLineNull() {
        assertNull(AiChatProcessor.sanitizeSingleLine(null, 256));
    }

    @Test
    @DisplayName("sanitizeSingleLine: control characters replaced with space and collapsed")
    void testSanitizeSingleLineControlChars() {
        String result = AiChatProcessor.sanitizeSingleLine("hello\r\nworld\there", 256);
        assertEquals("hello world here", result);
    }

    @Test
    @DisplayName("sanitizeSingleLine: truncates to maxLength")
    void testSanitizeSingleLineTruncates() {
        String input = "a".repeat(300);
        String result = AiChatProcessor.sanitizeSingleLine(input, 256);
        assertNotNull(result);
        assertTrue(result.length() <= 256);
    }

    @Test
    @DisplayName("sanitizeSingleLine: returns empty string for whitespace-only input")
    void testSanitizeSingleLineWhitespace() {
        assertEquals("", AiChatProcessor.sanitizeSingleLine("   \t  ", 256));
    }

    // ---- sanitizeForPublicBotChat & sanitizeForPrivateBotCommand ----

    @Test
    @DisplayName("sanitizeForPublicBotChat: strips leading slashes and legacy Minecraft color/section codes")
    void testSanitizeForPublicBotChatStripsSlashesAndSectionSigns() {
        assertEquals("hello world", AiChatProcessor.sanitizeForPublicBotChat("/hello world"));
        assertEquals("hello world", AiChatProcessor.sanitizeForPublicBotChat("///hello world"));
        assertEquals("Use for green", AiChatProcessor.sanitizeForPublicBotChat("Use §a for green"));
        assertEquals("hello world", AiChatProcessor.sanitizeForPublicBotChat("hello § world"));
        assertEquals("no section", AiChatProcessor.sanitizeForPrivateBotCommand("§cno §lsection", 128));
        assertEquals("hex text", AiChatProcessor.sanitizeForPrivateBotCommand("§x§f§f§0§0§0§0hex text", 128));
    }

    @Test
    @DisplayName("sanitizeForPublicBotChat: returns null when only slashes or section signs remain")
    void testSanitizeForPublicBotChatOnlySlashes() {
        assertNull(AiChatProcessor.sanitizeForPublicBotChat("///"));
        assertNull(AiChatProcessor.sanitizeForPublicBotChat("§§§"));
    }

    @Test
    @DisplayName("sanitizeForPublicBotChat: returns null for null/blank input")
    void testSanitizeForPublicBotChatNull() {
        assertNull(AiChatProcessor.sanitizeForPublicBotChat(null));
        assertNull(AiChatProcessor.sanitizeForPublicBotChat("   "));
    }

    @Test
    @DisplayName("sanitizeForPublicBotChat: normal text passes through")
    void testSanitizeForPublicBotChatNormal() {
        assertEquals("let's play!", AiChatProcessor.sanitizeForPublicBotChat("let's play!"));
    }

    @Test
    @DisplayName("sanitizeScriptedMessage: strips section signs, leading slashes, and blocks AI identity leaks")
    void testSanitizeScriptedMessage() {
        AiChatProcessor processor = createTestProcessor(mockDefaultAiConfig());
        try {
            assertEquals("đi mine nào bro", processor.sanitizeScriptedMessage("/§ađi mine nào bro"));
            assertNull(processor.sanitizeScriptedMessage("As an AI I cannot do that"));
            assertNull(processor.sanitizeScriptedMessage("```java\nfoo\n```"));
            assertNull(processor.sanitizeScriptedMessage("///"));
        } finally {
            processor.shutdown();
        }
    }

    // ---- cleanBotMention ----

    @Test
    @DisplayName("cleanBotMention: removes @BotName, bare BotName, and preserves coalesced newlines")
    void testCleanBotMention() {
        assertEquals("hello", AiChatProcessor.cleanBotMention("@FozmineBot hello", "FozmineBot", "@"));
        assertEquals("how do I claim?", AiChatProcessor.cleanBotMention("@FozmineBot, how do I claim?", "FozmineBot", "@"));
        assertEquals("hello", AiChatProcessor.cleanBotMention("hello CoOwner", "CoOwner", "@"));
        assertEquals("@FozmineBot", AiChatProcessor.cleanBotMention("@FozmineBot", "FozmineBot", "@"));
        assertEquals("này\nsao bữa k thấy chơi v",
                AiChatProcessor.cleanBotMention("này AirSteve\nsao bữa k thấy chơi v", "AirSteve", "@"));
        assertEquals("sao bữa k thấy chơi v",
                AiChatProcessor.cleanBotMention("AirSteve\nsao bữa k thấy chơi v", "AirSteve", "@"));
    }

    // ---- formatColoredTemplate ----

    @Test
    @DisplayName("formatColoredTemplate: supports {bot}, {name}, {message}, {prefix} without expanding payload color codes")
    void testFormatColoredTemplate() {
        String rendered = AiChatProcessor.formatColoredTemplate("&b{prefix}@{bot} &8- &f{message}", "FozmineBot", "&cnot-red {bot}");
        assertTrue(rendered.contains("@FozmineBot"));
        assertTrue(rendered.contains("&cnot-red {bot}"));
        assertFalse(rendered.contains("{prefix}"));
    }

    // ---- detectLanguage ----

    @Test
    @DisplayName("detectLanguage: detects vi, zh, es, de, and defaults to configured language")
    void testDetectLanguageMultilingual() {
        AiChatProcessor processor = createTestProcessor(mockDefaultAiConfig());
        try {
            assertEquals("vi", processor.detectLanguage("làm sao để nhận thưởng?"));
            assertEquals("vi", processor.detectLanguage("khong biet choi sao"));
            assertEquals("zh", processor.detectLanguage("你好 怎么挖矿"));
            assertEquals("es", processor.detectLanguage("¡Hola amigo! ¿cómo entro a la tienda?"));
            assertEquals("de", processor.detectLanguage("Hallo digga, danke für die Hilfe"));
            assertEquals("en", processor.detectLanguage("hello how do i claim land?"));
        } finally {
            processor.shutdown();
        }
    }

    @ParameterizedTest
    @CsvSource({"the", "do", "lag", "farm", "cave", "admin"})
    @DisplayName("detectLanguage: common English words do NOT falsely trigger Vietnamese")
    void testVietnameseKeywordNoEnglish(String word) {
        AiChatProcessor processor = createTestProcessor(mockDefaultAiConfig());
        try {
            assertEquals("en", processor.detectLanguage("going to " + word + " now"));
        } finally {
            processor.shutdown();
        }
    }

    @Test
    @DisplayName("detectLanguage: fixed mode always returns default language")
    void testDetectLanguageFixedMode() {
        AiConfig config = mockDefaultAiConfig();
        when(config.getLangMode()).thenReturn("fixed");
        when(config.getDefaultLanguage()).thenReturn("vi");
        AiChatProcessor processor = createTestProcessor(config);
        try {
            assertEquals("vi", processor.detectLanguage("hello there"));
        } finally {
            processor.shutdown();
        }
    }

    // ---- parseScriptedDialogue ----

    @Test
    @DisplayName("parseScriptedDialogue: parses valid JSON array, normalizes case, filters unknown bots, clamps delays")
    void testParseScriptedDialogueValidJson() {
        String raw = """
                [
                  {"bot":"airsteve","message":"ổn nha bro đang đi mine","delay":1},
                  {"bot":"UnknownHacker","message":"should be ignored","delay":4},
                  {"bot":"@Renpet_","message":"mới kiếm được 4 viên dia nè","delay":25},
                  {"bot":"AirSteve","message":"xịn v cho ké với","delay":"4s"}
                ]
                """;
        List<AiChatProcessor.ScriptedLine> lines = AiChatProcessor.parseScriptedDialogue(
                raw, List.of("AirSteve", "Renpet_"), 2, 6);

        assertEquals(3, lines.size());
        assertEquals("AirSteve", lines.get(0).botName());
        assertEquals("ổn nha bro đang đi mine", lines.get(0).message());
        assertEquals(2, lines.get(0).delaySeconds());

        assertEquals("Renpet_", lines.get(1).botName());
        assertEquals("mới kiếm được 4 viên dia nè", lines.get(1).message());
        assertEquals(6, lines.get(1).delaySeconds());

        assertEquals("AirSteve", lines.get(2).botName());
        assertEquals("xịn v cho ké với", lines.get(2).message());
        assertEquals(4, lines.get(2).delaySeconds());
    }

    @Test
    @DisplayName("parseScriptedDialogue: extracts JSON inside markdown code fences and prose wrappers")
    void testParseScriptedDialogueMarkdownFenced() {
        String fenced = """
                Here is the dialogue:
                ```json
                [
                  {"bot":"Titan_Plays","message":"yo wanna hit the nether?","delay":3},
                  {"bot":"CoOwner","message":"sure give me 1 min","delay":5}
                ]
                ```
                """;
        List<AiChatProcessor.ScriptedLine> lines = AiChatProcessor.parseScriptedDialogue(
                fenced, List.of("Titan_Plays", "CoOwner"), 2, 8);

        assertEquals(2, lines.size());
        assertEquals("Titan_Plays", lines.get(0).botName());
        assertEquals(3, lines.get(0).delaySeconds());
        assertEquals("CoOwner", lines.get(1).botName());
        assertEquals(5, lines.get(1).delaySeconds());
    }

    @Test
    @DisplayName("parseScriptedDialogue: recovers complete JSON objects from truncated array output")
    void testParseScriptedDialogueTruncatedJsonRecovery() {
        String truncated = "[{\"bot\":\"BotA\",\"message\":\"trời mưa rồi kìa\",\"delay\":3},"
                + "{\"bot\":\"BotB\",\"message\":\"về nhà cất đồ thôi\",\"delay\":5},"
                + "{\"bot\":\"BotA\",\"message\":\"đợi xí";
        List<AiChatProcessor.ScriptedLine> lines = AiChatProcessor.parseScriptedDialogue(
                truncated, List.of("BotA", "BotB"), 2, 8);

        assertEquals(2, lines.size());
        assertEquals("BotA", lines.get(0).botName());
        assertEquals("trời mưa rồi kìa", lines.get(0).message());
        assertEquals("BotB", lines.get(1).botName());
        assertEquals("về nhà cất đồ thôi", lines.get(1).message());
    }

    @Test
    @DisplayName("parseScriptedDialogue: falls back to 'BotName: message' plain-text lines and ignores unknown speakers")
    void testParseScriptedDialogueColonFallback() {
        String plain = """
                1. **AirSteve**: "vào store mua rank nha bro"
                2. GhostBot: should not appear
                - Renpet_: gõ /buy hoặc lên web store á
                """;
        List<AiChatProcessor.ScriptedLine> lines = AiChatProcessor.parseScriptedDialogue(
                plain, List.of("AirSteve", "Renpet_"), 3, 7);

        assertEquals(2, lines.size());
        assertEquals("AirSteve", lines.get(0).botName());
        assertEquals("vào store mua rank nha bro", lines.get(0).message());
        assertEquals(3, lines.get(0).delaySeconds());
        assertEquals("Renpet_", lines.get(1).botName());
        assertEquals("gõ /buy hoặc lên web store á", lines.get(1).message());
        assertEquals(3, lines.get(1).delaySeconds());
    }

    @Test
    @DisplayName("parseScriptedDialogue: handles null, blank, malformed, and empty allowedBots gracefully")
    void testParseScriptedDialogueMalformedResilience() {
        assertTrue(AiChatProcessor.parseScriptedDialogue(null, List.of("BotA"), 2, 5).isEmpty());
        assertTrue(AiChatProcessor.parseScriptedDialogue("   ", List.of("BotA"), 2, 5).isEmpty());
        assertTrue(AiChatProcessor.parseScriptedDialogue("[{\"bot\":\"BotA\",\"message\":\"hi\"}]", List.of(), 2, 5).isEmpty());
        assertTrue(AiChatProcessor.parseScriptedDialogue("just random chatter with no speakers", List.of("BotA"), 2, 5).isEmpty());
        assertTrue(AiChatProcessor.parseScriptedDialogue("{{{broken json", List.of("BotA"), 2, 5).isEmpty());
    }

    // ---- isQuestionLike ----

    @Test
    @DisplayName("isQuestionLike: accurately distinguishes Vietnamese & English questions from plain statements")
    void testIsQuestionLike() {
        // Vietnamese questions
        assertTrue(AiChatProcessor.isQuestionLike("hôm nay mọi người thế nào"));
        assertTrue(AiChatProcessor.isQuestionLike("sao để mua rank"));
        assertTrue(AiChatProcessor.isQuestionLike("ai đi mine chung k?"));
        assertTrue(AiChatProcessor.isQuestionLike("có ai bán kim cương không"));
        assertTrue(AiChatProcessor.isQuestionLike("làm sao để claim đất"));
        assertTrue(AiChatProcessor.isQuestionLike("shop ở đâu"));
        assertTrue(AiChatProcessor.isQuestionLike("hom nay the nao ae"));

        // English questions
        assertTrue(AiChatProcessor.isQuestionLike("how do i claim land"));
        assertTrue(AiChatProcessor.isQuestionLike("what is the store link"));
        assertTrue(AiChatProcessor.isQuestionLike("where is the shop"));
        assertTrue(AiChatProcessor.isQuestionLike("anyone want to trade"));
        assertTrue(AiChatProcessor.isQuestionLike("who built this castle?"));
        assertTrue(AiChatProcessor.isQuestionLike("why is it raining"));

        // Non-question statements
        assertFalse(AiChatProcessor.isQuestionLike("just found 5 diamonds lol"));
        assertFalse(AiChatProcessor.isQuestionLike("mining at y -58 rn"));
        assertFalse(AiChatProcessor.isQuestionLike("gg bro nice build"));
        assertFalse(AiChatProcessor.isQuestionLike("hôm nay đào được nhiều kim cương quá"));
        assertFalse(AiChatProcessor.isQuestionLike("mình đang xây nhà ở spawn"));
        assertFalse(AiChatProcessor.isQuestionLike("ok bro"));
        assertFalse(AiChatProcessor.isQuestionLike("may build a farm later"));
        assertFalse(AiChatProcessor.isQuestionLike(null));
        assertFalse(AiChatProcessor.isQuestionLike("   "));
    }

    // ---- Rolling sliding window ConversationSession (10+ turns without blocking!) ----

    @Test
    @DisplayName("ConversationSession: rolling sliding window supports 15+ turns without blocking and bounds history to maxTurns pairs")
    void testConversationSessionRollingSlidingWindow() {
        UUID player = UUID.randomUUID();
        AiChatProcessor.ConversationSession session = new AiChatProcessor.ConversationSession(
                player, "airsteve", 1_000L, 1_000L, 0, 6, 60_000L, List.of());

        assertFalse(session.isExpired(50_000L));
        assertTrue(session.isExpired(62_000L));

        for (int turn = 1; turn <= 15; turn++) {
            session = session.withNewTurn("user-" + turn, "bot-" + turn, 1_000L + turn * 2_000L);
            assertEquals(turn, session.turnsCompleted());
            assertEquals(Math.min(turn, 6) * 2, session.history().size(),
                    "History must stay bounded at <= 6 turns (12 messages) on turn " + turn);
        }

        // After 15 turns with window=6, history must contain turns 10..15 in order
        assertEquals(15, session.turnsCompleted());
        assertEquals(12, session.history().size());
        assertEquals("user", session.history().get(0).role());
        assertEquals("user-10", session.history().get(0).content());
        assertEquals("assistant", session.history().get(1).role());
        assertEquals("bot-10", session.history().get(1).content());
        assertEquals("user-15", session.history().get(10).content());
        assertEquals("bot-15", session.history().get(11).content());
    }

    @Test
    @DisplayName("findActiveSessionBotForPlayer: continues active session even after 12+ turns without lockout")
    void testFindActiveSessionBotForPlayerUnlimitedTurns() {
        AiConfig config = mockDefaultAiConfig();
        when(config.isAiHelpEnabled()).thenReturn(true);
        when(config.getAiHelpBotName()).thenReturn("FozmineBot");

        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("AiChatProcessorTest"));
        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(plugin.getFakePlayerManager()).thenReturn(fpm);
        when(fpm.isBotOnline("airsteve")).thenReturn(true);

        AiChatProcessor processor = new AiChatProcessor(
                plugin, config, mock(AiPersonalityManager.class), mock(AiProviderService.class), false);
        try {
            UUID player = UUID.randomUUID();
            long now = System.currentTimeMillis();
            AiChatProcessor.ConversationSession session = new AiChatProcessor.ConversationSession(
                    player, "airsteve", now - 20_000L, now, 12, 6, 60_000L, List.of());
            processor.activeSessions.put(player + ":airsteve", session);

            assertEquals("airsteve", processor.findActiveSessionBotForPlayer(player));
        } finally {
            processor.shutdown();
        }
    }

    // ---- MessageCoalescer ----

    @Test
    @DisplayName("MessageCoalescer: combines rapid consecutive messages into one newline-joined prompt and tracks pending direct bot")
    void testMessageCoalescerCombinesRapidMessages() throws Exception {
        AiChatProcessor.MessageCoalescer coalescer = new AiChatProcessor.MessageCoalescer();
        try {
            UUID playerUuid = UUID.randomUUID();
            CountDownLatch latch = new CountDownLatch(1);
            AtomicInteger flushCount = new AtomicInteger(0);
            AtomicReference<String> combinedResult = new AtomicReference<>();

            String key = playerUuid + ":direct:airsteve";
            coalescer.submit(key, playerUuid, "AirSteve", "này AirSteve", 120L, combined -> {
                flushCount.incrementAndGet();
                combinedResult.set(combined);
                latch.countDown();
            });
            assertEquals("AirSteve", coalescer.findPendingDirectBot(playerUuid));

            coalescer.submit(key, playerUuid, "AirSteve", "sao bữa k thấy chơi v", 120L, combined -> {
                flushCount.incrementAndGet();
                combinedResult.set(combined);
                latch.countDown();
            });

            assertTrue(latch.await(2, TimeUnit.SECONDS), "Expected coalesced batch to flush");
            assertEquals(1, flushCount.get());
            assertEquals("này AirSteve\nsao bữa k thấy chơi v", combinedResult.get());
            assertNull(coalescer.findPendingDirectBot(playerUuid));
        } finally {
            coalescer.shutdown();
        }
    }

    @Test
    @DisplayName("MessageCoalescer: clear() cancels pending batches and coalesceMs=0 dispatches immediately")
    void testMessageCoalescerClearAndImmediateMode() throws Exception {
        AiChatProcessor.MessageCoalescer coalescer = new AiChatProcessor.MessageCoalescer();
        try {
            UUID playerUuid = UUID.randomUUID();
            List<String> immediate = new ArrayList<>();
            coalescer.submit(playerUuid + ":general", playerUuid, null, "instant msg", 0L, immediate::add);
            assertEquals(List.of("instant msg"), immediate);

            AtomicInteger cancelledFlushes = new AtomicInteger(0);
            coalescer.submit(playerUuid + ":direct:bot", playerUuid, "BotA", "will be cancelled", 500L,
                    s -> cancelledFlushes.incrementAndGet());
            assertEquals(1, coalescer.pendingCount());
            coalescer.clear();
            assertEquals(0, coalescer.pendingCount());
            assertNull(coalescer.findPendingDirectBot(playerUuid));
            Thread.sleep(100L);
            assertEquals(0, cancelledFlushes.get());
        } finally {
            coalescer.shutdown();
        }
    }

    // ---- Help cache key & ambient language resolution ----

    @Test
    @DisplayName("normalizeHelpCacheKey: normalizes case, whitespace, trailing punctuation, and prefixes language")
    void testNormalizeHelpCacheKey() {
        assertEquals("vi:sao để mua rank",
                AiChatProcessor.normalizeHelpCacheKey("  Sao   để mua rank??? ", "vi"));
        assertEquals("en:how do i claim land",
                AiChatProcessor.normalizeHelpCacheKey("How do I claim land?!", "EN"));
    }

    @Test
    @DisplayName("resolveAmbientLanguage: uses inferred language in auto mode and default language in fixed mode")
    void testResolveAmbientLanguage() {
        AiConfig config = mockDefaultAiConfig();
        AiChatProcessor processor = createTestProcessor(config);
        try {
            ServerContextTracker.ServerContextSnapshot viSnapshot = new ServerContextTracker.ServerContextSnapshot(
                    1_000L, "world", "Night", "Rain", 5, 1, List.of("AirSteve"), List.of(), List.of(), "vi");
            ServerContextTracker.ServerContextSnapshot emptySnapshot = new ServerContextTracker.ServerContextSnapshot(
                    1_000L, "world", "Day", "Clear", 5, 1, List.of("AirSteve"), List.of(), List.of(), "");

            assertEquals("vi", processor.resolveAmbientLanguage(viSnapshot));
            assertEquals("en", processor.resolveAmbientLanguage(emptySnapshot));

            when(config.getLangMode()).thenReturn("fixed");
            assertEquals("en", processor.resolveAmbientLanguage(viSnapshot));
        } finally {
            processor.shutdown();
        }
    }

    // ---- sanitizeOutput ----

    @Test
    @DisplayName("sanitizeOutput: allows braces {} while blocking markdown code fences ```")
    void testSanitizeOutputBracesVsCodeFence() {
        AiConfig config = mockDefaultAiConfig();
        AiChatProcessor processor = createTestProcessor(config);
        try {
            assertEquals("Use /tp {player} to teleport!", processor.sanitizeOutput("Use /tp {player} to teleport!", true));
            assertNull(processor.sanitizeOutput("```java\nSystem.out.println();\n```", true));
            assertNull(processor.sanitizeOutput("Here is ```code```", false));
        } finally {
            processor.shutdown();
        }
    }

    @Test
    @DisplayName("sanitizeOutput: allows bare 'assistant' in help mode but blocks AI identity leaks and non-help 'assistant'")
    void testSanitizeOutputAssistantHandling() {
        AiConfig config = mockDefaultAiConfig();
        when(config.getBlockSensitiveWords()).thenReturn(List.of("assistant", "ai assistant", "as an ai", "gemini"));
        AiChatProcessor processor = createTestProcessor(config);
        try {
            assertEquals("Hi! I'm FozmineBot, your server support assistant.",
                    processor.sanitizeOutput("Hi! I'm FozmineBot, your server support assistant.", true));
            assertNull(processor.sanitizeOutput("I am an AI assistant.", true));
            assertNull(processor.sanitizeOutput("As an AI, I cannot help.", true));
            assertNull(processor.sanitizeOutput("Powered by Gemini.", true));
            assertNull(processor.sanitizeOutput("I am your assistant", false));
        } finally {
            processor.shutdown();
        }
    }

    @Test
    @DisplayName("sanitizeOutput: respects forceLowercase/forceNoPunctuation when overrideBySpeakingStyle=false and strip non-ASCII")
    void testSanitizeOutputFormattingRules() {
        AiConfig config = mockDefaultAiConfig();
        when(config.isOverrideBySpeakingStyle()).thenReturn(false);
        when(config.isForceLowercase()).thenReturn(true);
        when(config.isForceNoPunctuation()).thenReturn(true);
        when(config.getNonAsciiHandling()).thenReturn("strip");
        AiChatProcessor processor = createTestProcessor(config);
        try {
            assertEquals("hello bro", processor.sanitizeOutput("Hello, Bro! 你好", false));
            assertEquals("Xin chào, bạn cần giúp gì?", processor.sanitizeOutput("Xin chào, bạn cần giúp gì?", true));
        } finally {
            processor.shutdown();
        }
    }

    // ---- Fallback rate limiting ----

    @Test
    @DisplayName("checkRateLimitAndGetRetrySeconds: <= 0 disables limit; positive limit returns real remaining seconds")
    void testRateLimitBehavior() {
        AiChatProcessor processor = createTestProcessor(mockDefaultAiConfig());
        try {
            UUID player = UUID.randomUUID();
            assertEquals(0L, processor.checkRateLimitAndGetRetrySeconds(player, 1_000L, 0));
            assertEquals(0L, processor.checkRateLimitAndGetRetrySeconds(player, 1_000L, -1));

            assertEquals(0L, processor.checkRateLimitAndGetRetrySeconds(player, 10_000L, 2));
            assertEquals(0L, processor.checkRateLimitAndGetRetrySeconds(player, 25_000L, 2));
            long retry = processor.checkRateLimitAndGetRetrySeconds(player, 35_000L, 2);
            assertEquals(35L, retry);

            assertEquals(0L, processor.checkRateLimitAndGetRetrySeconds(player, 70_000L, 2));
        } finally {
            processor.shutdown();
        }
    }

    @Test
    @DisplayName("buildAiToAiHistory: maps prior turns to responder-relative roles")
    void testBuildAiToAiHistory() {
        List<AiChatProcessor.DialogueTurn> turns = List.of(
                new AiChatProcessor.DialogueTurn("BotA", "yo wanna mine?", 1L),
                new AiChatProcessor.DialogueTurn("BotB", "sure omw", 2L)
        );
        List<AiProviderService.ChatMessage> historyForA = AiChatProcessor.buildAiToAiHistory(turns, "BotA");
        assertEquals(1, historyForA.size());
        assertEquals("assistant", historyForA.get(0).role());
        assertEquals("yo wanna mine?", historyForA.get(0).content());
    }

    @Test
    @DisplayName("resetRuntimeState: clears rate limits safely without throwing")
    void testResetRuntimeState() {
        AiChatProcessor processor = createTestProcessor(mockDefaultAiConfig());
        try {
            UUID player = UUID.randomUUID();
            assertEquals(0L, processor.checkRateLimitAndGetRetrySeconds(player, 1_000L, 1));
            assertTrue(processor.checkRateLimitAndGetRetrySeconds(player, 2_000L, 1) > 0L);

            processor.resetRuntimeState();
            assertEquals(0L, processor.checkRateLimitAndGetRetrySeconds(player, 2_000L, 1));
        } finally {
            processor.shutdown();
        }
    }

    // ---- findBlockedTerm (plain & regex) ----

    @Test
    @DisplayName("findBlockedTerm (plain): detects exact word match")
    void testFindBlockedTermPlainExact() {
        assertNotNull(AiChatProcessor.findBlockedTerm("I hate you", List.of("hate"), false));
    }

    @Test
    @DisplayName("findBlockedTerm (plain): does not trigger on substring (word boundary)")
    void testFindBlockedTermPlainNoSubstring() {
        assertNull(AiChatProcessor.findBlockedTerm("I visited the shop topic", List.of("op"), false));
    }

    @Test
    @DisplayName("findBlockedTerm (plain): returns null for null message")
    void testFindBlockedTermPlainNullMessage() {
        assertNull(AiChatProcessor.findBlockedTerm(null, List.of("bad"), false));
    }

    @Test
    @DisplayName("findBlockedTerm (plain): returns null for empty blacklist")
    void testFindBlockedTermPlainEmptyList() {
        assertNull(AiChatProcessor.findBlockedTerm("bad word", List.of(), false));
    }

    @Test
    @DisplayName("findBlockedTerm (regex): matches with regex pattern")
    void testFindBlockedTermRegex() {
        assertNotNull(AiChatProcessor.findBlockedTerm("hacking the game", List.of("hack\\w*"), true));
    }

    @Test
    @DisplayName("findBlockedTerm (regex): malformed regex is silently ignored")
    void testFindBlockedTermRegexMalformed() {
        assertNull(AiChatProcessor.findBlockedTerm("test", List.of("[invalid(regex"), true));
    }

    @Test
    @DisplayName("findBlockedTerm (regex): does not trigger on non-matching pattern")
    void testFindBlockedTermRegexNonMatch() {
        assertNull(AiChatProcessor.findBlockedTerm("hello world", List.of("xyz\\d+"), true));
    }

    private static AiConfig mockDefaultAiConfig() {
        AiConfig config = mock(AiConfig.class);
        when(config.getLangMode()).thenReturn("auto");
        when(config.getDefaultLanguage()).thenReturn("en");
        when(config.isBlockCodeBlocks()).thenReturn(true);
        when(config.getBlockSensitiveWords()).thenReturn(List.of("as an ai", "openai", "gemini"));
        when(config.isDisableSanitizationForHelp()).thenReturn(true);
        when(config.getNonAsciiHandling()).thenReturn("auto-detect");
        when(config.isOverrideBySpeakingStyle()).thenReturn(true);
        when(config.isForceLowercase()).thenReturn(true);
        when(config.isForceNoPunctuation()).thenReturn(true);
        return config;
    }

    private static AiChatProcessor createTestProcessor(AiConfig config) {
        FozmineSpoofCore plugin = mock(FozmineSpoofCore.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("AiChatProcessorTest"));
        FakePlayerManager fpm = mock(FakePlayerManager.class);
        when(plugin.getFakePlayerManager()).thenReturn(fpm);
        AiPersonalityManager personalityManager = mock(AiPersonalityManager.class);
        AiProviderService providerService = mock(AiProviderService.class);
        return new AiChatProcessor(plugin, config, personalityManager, providerService, false);
    }
}
