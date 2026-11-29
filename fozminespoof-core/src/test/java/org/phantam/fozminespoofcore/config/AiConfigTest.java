package org.phantam.fozminespoofcore.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiConfigTest {

    @TempDir
    Path tempDir;

    private JavaPlugin plugin;
    private YamlConfiguration rootConfig;
    private ConfigManager configManager;
    private Path aiConfigFile;

    @BeforeEach
    void setUp() throws Exception {
        Path messagesFile = tempDir.resolve("messages.yml");
        Files.writeString(messagesFile, "system:\n  prefix: \"&7[FozmineSpoof] \"\n  reload-success: \"&aReloaded!\"\n");

        Path chatsDir = tempDir.resolve("chats");
        Files.createDirectories(chatsDir);
        aiConfigFile = chatsDir.resolve("ai-chat-bot.yml");

        try (InputStream in = getClass().getClassLoader().getResourceAsStream("chats/ai-chat-bot.yml")) {
            assertNotNull(in, "Bundled chats/ai-chat-bot.yml resource must exist on test classpath");
            Files.copy(in, aiConfigFile);
        }

        Logger logger = Logger.getLogger("AiConfigTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);

        rootConfig = new YamlConfiguration();
        rootConfig.set("chat-system.enable", true);
        rootConfig.set("chat-system.mode", "normal");

        plugin = mock(JavaPlugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.getConfig()).thenReturn(rootConfig);

        configManager = new ConfigManager(plugin);
    }

    @Test
    @DisplayName("Bundled deduplicated chats/ai-chat-bot.yml delegates credentials, rate limits, language, format, and timezone cleanly")
    void testBundledResourceDefaults() throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("ai-config.yml")) {
            assertNotNull(in, "Bundled ai-config.yml resource must exist on test classpath");
            Files.copy(in, tempDir.resolve("ai-config.yml"));
        }
        rootConfig.set("Plugin-settings.timezone", "Asia/Ho_Chi_Minh");
        rootConfig.set("chat-system.translation-target", "auto");
        rootConfig.set("chat-system.fallback-language", "en");
        configManager.reloadAllConfigs();

        AiBehaviorConfig behaviorConfig = new AiBehaviorConfig(plugin);
        AiConfig aiConfig = new AiConfig(plugin, configManager, behaviorConfig);

        assertEquals("GEMINI", aiConfig.getModelProvider());
        assertFalse(aiConfig.hasConfiguredApiKey(), "Placeholder API key must not count as configured");
        assertEquals("gemini-2.5-flash-lite", aiConfig.getActiveModelName());
        assertEquals(1024, aiConfig.getMaxTokens());
        assertEquals(0.45, aiConfig.getTemperature(), 1e-6);
        assertEquals("auto", aiConfig.getLangMode());
        assertEquals("en", aiConfig.getDefaultLanguage());
        assertEquals(200, aiConfig.getMaxInputLength());
        assertEquals("Asia/Ho_Chi_Minh", aiConfig.getTimeZone());
        assertEquals("00:00-24:00", aiConfig.getActiveHours());
        assertEquals("normal", aiConfig.getChatFormatMethod());
        assertEquals(0.75, aiConfig.getPlayerToAiChance(), 1e-6);
        assertEquals(0.92, aiConfig.getDirectMentionResponseChance(), 1e-6);
        assertTrue(aiConfig.isGeneralChatEnabled());
        assertEquals(0.45, aiConfig.getGeneralChatResponseChance(), 1e-6);
        assertEquals(0.80, aiConfig.getGeneralChatQuestionChance(), 1e-6);
        int responders = aiConfig.getGeneralChatRespondersCount();
        assertTrue(responders >= 1 && responders <= 2);
        assertEquals(3.0, aiConfig.getGeneralChatStaggerDelay().getMin(), 1e-6);
        assertEquals(7.0, aiConfig.getGeneralChatStaggerDelay().getMax(), 1e-6);
        long generalCooldown = aiConfig.getGeneralChatCooldownMs();
        assertTrue(generalCooldown >= 12_000L && generalCooldown <= 25_000L);

        assertEquals(0.55, aiConfig.getAiToAiInitiateChance(), 1e-6);
        assertEquals(90.0, aiConfig.getAiToAiIntervalSeconds().getMin(), 1e-6);
        assertEquals(180.0, aiConfig.getAiToAiIntervalSeconds().getMax(), 1e-6);
        assertEquals(1, aiConfig.getAiToAiConcurrentGroups());
        int participants = aiConfig.getAiToAiParticipantsPerGroup();
        assertTrue(participants >= 2 && participants <= 3);
        int msgsPerGroup = aiConfig.getAiToAiMessagesPerGroup();
        assertTrue(msgsPerGroup >= 2 && msgsPerGroup <= 4);
        assertEquals(4.0, aiConfig.getAiToAiLineDelaySeconds().getMin(), 1e-6);
        assertEquals(10.0, aiConfig.getAiToAiLineDelaySeconds().getMax(), 1e-6);
        assertTrue(aiConfig.isAiToAiContextAware());

        assertEquals(3, aiConfig.getPlayerBurstCapacity());
        assertEquals(4, aiConfig.getPlayerRefillPerMinute());
        assertEquals(12, aiConfig.getGlobalMaxRequestsPerMinute());
        assertEquals(2, aiConfig.getMaxConcurrentRequests());
        assertEquals(12, aiConfig.getMaxQueuedRequests());
        assertEquals(1500L, aiConfig.getMessageCoalesceMs());
        assertEquals(6, aiConfig.getMaxHistoryTurns());
        assertEquals(300, aiConfig.getHelpCacheTtlSeconds());

        assertEquals("FozmineBot", aiConfig.getAiHelpBotName());
        assertEquals("", aiConfig.getTimeoutMessage());
        assertFalse(aiConfig.getSystemRule().isBlank());
        assertFalse(aiConfig.getAiHelpServerPrompt().isBlank());
        assertFalse(aiConfig.getBlockSensitiveWords().contains("assistant"),
                "Default block-sensitive-words must not contain bare 'assistant' which collides with ai-help prompt");
        assertTrue(aiConfig.getBlockSensitiveWords().contains("ai assistant"));
        assertTrue(aiConfig.getAiHelpServerKnowledgeBase().containsKey("store"));

        // Verify fixed translation-target delegation from config.yml
        rootConfig.set("chat-system.translation-target", "vi");
        configManager.reloadAllConfigs();
        assertEquals("fixed", aiConfig.getLangMode());
        assertEquals("vi", aiConfig.getDefaultLanguage());
    }

    @Test
    @DisplayName("3-arg AiConfig delegates provider/credentials/endpoint/rate-limits to ai-config.yml and falls back to legacy ai-chat-bot.yml")
    void testDelegationToAiBehaviorConfigAndLegacyFallback() throws Exception {
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                api:
                  provider: "CUSTOM"
                  api-key: ""
                  endpoint: "http://localhost:11434/v1/chat/completions"
                  model: "qwen2.5:7b"
                  max-tokens: 512
                  temperature: 0.6
                  rate-limiting:
                    global-max-requests-per-minute: 30
                    max-concurrent-requests: 4
                    max-queued-requests: 16
                    player-burst-capacity: 5
                    player-refill-per-minute: 8
                """);

        AiBehaviorConfig behaviorConfig = new AiBehaviorConfig(plugin);
        AiConfig delegated = new AiConfig(plugin, configManager, behaviorConfig);

        assertEquals("CUSTOM", delegated.getModelProvider());
        assertEquals("qwen2.5:7b", delegated.getActiveModelName());
        assertEquals("http://localhost:11434/v1/chat/completions", delegated.getCustomEndpoint());
        assertEquals(512, delegated.getMaxTokens());
        assertEquals(0.6, delegated.getTemperature(), 1e-6);
        assertEquals(30, delegated.getGlobalMaxRequestsPerMinute());
        assertEquals(4, delegated.getMaxConcurrentRequests());
        assertEquals(16, delegated.getMaxQueuedRequests());
        assertEquals(5, delegated.getPlayerBurstCapacity());
        assertEquals(8, delegated.getPlayerRefillPerMinute());

        // Legacy fallback when ai-config.yml has placeholder key but chats/ai-chat-bot.yml still has a valid key
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: false
                api:
                  provider: "GEMINI"
                  api-key: "YOUR_API_KEY_HERE"
                """);
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "GPT"
                  api-key: "sk-legacy-chat-key-999"
                  providers:
                    gpt:
                      model-name: "gpt-4o-mini"
                """);
        behaviorConfig.reload();
        delegated.reload();
        assertEquals("GPT", delegated.getModelProvider());
        assertEquals("sk-legacy-chat-key-999", delegated.getApiKey());
        assertTrue(delegated.hasConfiguredApiKey());
        assertEquals("gpt-4o-mini", delegated.getActiveModelName());
    }

    @Test
    @DisplayName("AI Chat v2 config getters stay backwards-compatible on legacy YAML and respect explicit overrides")
    void testV2BackwardsCompatibilityAndCustomOverrides() throws Exception {
        // 1. Legacy v1 file without new v2 keys (only max-requests-per-minute: 2 and max-responses-per-session: "3-4")
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "GPT"
                  timing:
                    max-responses-per-session: "3-4"
                  security-safeguards:
                    rate-limiting:
                      max-requests-per-minute: 2
                """);
        AiConfig aiConfig = new AiConfig(plugin, configManager);
        assertEquals(6, aiConfig.getPlayerBurstCapacity());
        assertEquals(6, aiConfig.getPlayerRefillPerMinute(),
                "Legacy max-requests-per-minute: 2 should smoothly upgrade to Math.max(6, 2) = 6");
        assertEquals(4, aiConfig.getMaxHistoryTurns(),
                "Legacy max-responses-per-session: 3-4 should fall back to Math.max(4, 4) = 4");
        assertEquals(20, aiConfig.getGlobalMaxRequestsPerMinute());
        assertEquals(3, aiConfig.getMaxConcurrentRequests());
        assertEquals(12, aiConfig.getMaxQueuedRequests());
        assertEquals(1500L, aiConfig.getMessageCoalesceMs());
        assertEquals(300, aiConfig.getHelpCacheTtlSeconds());
        assertEquals(0.92, aiConfig.getDirectMentionResponseChance(), 1e-6);
        assertTrue(aiConfig.isGeneralChatEnabled());
        assertTrue(aiConfig.isAiToAiContextAware());
        assertEquals("gemini-3.1-flash-lite", aiConfig.getGeminiConfig().modelName());
        assertEquals(200, aiConfig.getMaxInputLength());
        assertEquals("", aiConfig.getTimeoutMessage());

        // 2. Legacy file with max-requests-per-minute: 0 disables per-player throttling; large max-responses carries over
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "GPT"
                  timing:
                    max-responses-per-session: "6-10"
                  security-safeguards:
                    rate-limiting:
                      max-requests-per-minute: 0
                """);
        aiConfig.reload();
        assertEquals(0, aiConfig.getPlayerRefillPerMinute(),
                "Legacy max-requests-per-minute <= 0 must keep per-player throttling disabled");
        assertEquals(10, aiConfig.getMaxHistoryTurns());

        // 3. Explicit v2 overrides
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "GEMINI"
                  timing:
                    message-coalesce-ms: 800
                    max-history-turns: 9
                  interaction-modes:
                    player-to-ai:
                      direct-mention-chance: 0.90
                      general-chat:
                        enabled: false
                        response-chance: 0.50
                        question-response-chance: 0.88
                        responders-count: "2-2"
                        reply-delay-stagger: "1-3"
                        cooldown-seconds: "5-5"
                    ai-to-ai:
                      interval-seconds: "30-60"
                      concurrent-groups: "2-2"
                      participants-per-group: "3-3"
                      messages-per-group: "4-4"
                      line-delay-seconds: "2-4"
                      context-aware: false
                    ai-help:
                      cache-ttl-seconds: 120
                  security-safeguards:
                    rate-limiting:
                      burst-capacity: 8
                      refill-per-minute: 16
                      global-requests-per-minute: 30
                      max-concurrent-requests: 5
                      max-queued-requests: 20
                """);
        aiConfig.reload();
        assertEquals(800L, aiConfig.getMessageCoalesceMs());
        assertEquals(9, aiConfig.getMaxHistoryTurns());
        assertEquals(0.90, aiConfig.getDirectMentionResponseChance(), 1e-6);
        assertFalse(aiConfig.isGeneralChatEnabled());
        assertEquals(0.50, aiConfig.getGeneralChatResponseChance(), 1e-6);
        assertEquals(0.88, aiConfig.getGeneralChatQuestionChance(), 1e-6);
        assertEquals(2, aiConfig.getGeneralChatRespondersCount());
        assertEquals(1.0, aiConfig.getGeneralChatStaggerDelay().getMin(), 1e-6);
        assertEquals(3.0, aiConfig.getGeneralChatStaggerDelay().getMax(), 1e-6);
        assertEquals(5_000L, aiConfig.getGeneralChatCooldownMs());
        assertEquals(30.0, aiConfig.getAiToAiIntervalSeconds().getMin(), 1e-6);
        assertEquals(60.0, aiConfig.getAiToAiIntervalSeconds().getMax(), 1e-6);
        assertEquals(2, aiConfig.getAiToAiConcurrentGroups());
        assertEquals(3, aiConfig.getAiToAiParticipantsPerGroup());
        assertEquals(4, aiConfig.getAiToAiMessagesPerGroup());
        assertEquals(2.0, aiConfig.getAiToAiLineDelaySeconds().getMin(), 1e-6);
        assertEquals(4.0, aiConfig.getAiToAiLineDelaySeconds().getMax(), 1e-6);
        assertFalse(aiConfig.isAiToAiContextAware());
        assertEquals(120, aiConfig.getHelpCacheTtlSeconds());
        assertEquals(8, aiConfig.getPlayerBurstCapacity());
        assertEquals(16, aiConfig.getPlayerRefillPerMinute());
        assertEquals(30, aiConfig.getGlobalMaxRequestsPerMinute());
        assertEquals(5, aiConfig.getMaxConcurrentRequests());
        assertEquals(20, aiConfig.getMaxQueuedRequests());
    }

    @Test
    @DisplayName("Trims provider/model/bot-name/mode strings, clamps max-tokens >= 1, lowercases language-hints, and preserves dotted KB keys")
    void testTrimmingClampingDottedKbAndLanguageHints() throws Exception {
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "  gemini  "
                  api-key: "  fake-test-token-value  "
                  providers:
                    gemini:
                      model-name: "  gemini-2.5-flash-lite  "
                      max-tokens: 0
                      temperature: 0.5
                  language-settings:
                    mode: " auto "
                    default-language: " VI "
                    language-hints:
                      VI: "Vietnamese gamer slang"
                      EN: "English gamer slang"
                  chat-format:
                    method: " custom "
                  interaction-modes:
                    ai-help:
                      enabled: true
                      bot-name: "  SupportBot  "
                      knowledge-base:
                        "mc.fozmine.net": "Server IP is mc.fozmine.net"
                        "store": "https://store.fozmine.net"
                """);

        rootConfig.set("chat-system.mode", "  ai  ");
        configManager.reloadAllConfigs();

        AiConfig aiConfig = new AiConfig(plugin, configManager);

        assertTrue(aiConfig.isEnabled(), "Trimmed '  ai  ' mode must enable AI");
        assertEquals("ai", configManager.getChatConfig().getMode());
        assertEquals("GEMINI", aiConfig.getModelProvider());
        assertEquals("gemini-2.5-flash-lite", aiConfig.getGeminiConfig().modelName());
        assertEquals("gemini-2.5-flash-lite", aiConfig.getActiveModelName());
        assertEquals(1, aiConfig.getGeminiConfig().maxTokens(), "Non-positive max-tokens must clamp to >= 1");
        assertEquals("vi", aiConfig.getDefaultLanguage());
        assertEquals("Vietnamese gamer slang", aiConfig.getLanguageHint("VI"));
        assertEquals("Vietnamese gamer slang", aiConfig.getLanguageHint("vi"));
        assertEquals("English gamer slang", aiConfig.getLanguageHint("unknown"));
        assertEquals("custom", aiConfig.getChatFormatMethod());
        assertEquals("SupportBot", aiConfig.getAiHelpBotName());
        assertEquals("Server IP is mc.fozmine.net", aiConfig.getAiHelpServerKnowledgeBase().get("mc.fozmine.net"));
        assertEquals("https://store.fozmine.net", aiConfig.getAiHelpServerKnowledgeBase().get("store"));
        assertFalse(aiConfig.getFormattedServerKnowledgeBase().contains("MemorySection"),
                "Dotted KB keys must not serialize as Bukkit MemorySection objects");
    }

    @Test
    @DisplayName("AiConfig.isEnabled() dynamically stays in sync across ConfigManager reloads")
    void testIsEnabledSyncsWithConfigReload() {
        AiConfig aiConfig = new AiConfig(plugin, configManager);
        assertFalse(aiConfig.isEnabled());

        rootConfig.set("chat-system.mode", "ai");
        configManager.reloadAllConfigs();
        assertTrue(aiConfig.isEnabled());

        rootConfig.set("chat-system.enable", false);
        configManager.reloadAllConfigs();
        assertFalse(aiConfig.isEnabled());
    }

    @Test
    @DisplayName("isInActiveHours handles 00:00-24:00, overnight 06:00-02:00, daytime, single-digit hours, and timezone aliases")
    void testActiveHoursAndTimezoneAliases() throws Exception {
        AiConfig aiConfig = new AiConfig(plugin, configManager);

        // Default 00:00-24:00 -> always active
        assertTrue(aiConfig.isInActiveHours(LocalTime.of(0, 0)));
        assertTrue(aiConfig.isInActiveHours(LocalTime.of(12, 30)));
        assertTrue(aiConfig.isInActiveHours(LocalTime.of(23, 59, 59)));

        // Overnight window 06:00-02:00
        Files.writeString(aiConfigFile, """
                ai-settings:
                  conditions:
                    time-zone: "Vietnam"
                    active-hours: "06:00-02:00"
                """);
        aiConfig.reload();
        assertTrue(aiConfig.isInActiveHours(LocalTime.of(0, 18)));
        assertTrue(aiConfig.isInActiveHours(LocalTime.of(1, 59)));
        assertFalse(aiConfig.isInActiveHours(LocalTime.of(2, 0)));
        assertFalse(aiConfig.isInActiveHours(LocalTime.of(5, 59)));
        assertTrue(aiConfig.isInActiveHours(LocalTime.of(6, 0)));
        assertTrue(aiConfig.isInActiveHours(LocalTime.of(23, 59)));

        // Single-digit overnight window 6:00-2:00
        Files.writeString(aiConfigFile, """
                ai-settings:
                  conditions:
                    active-hours: "6:00-2:00"
                """);
        aiConfig.reload();
        assertTrue(aiConfig.isInActiveHours(LocalTime.of(1, 0)));
        assertFalse(aiConfig.isInActiveHours(LocalTime.of(3, 0)));
        assertTrue(aiConfig.isInActiveHours(LocalTime.of(6, 0)));

        // Daytime window 08:00-18:00
        Files.writeString(aiConfigFile, """
                ai-settings:
                  conditions:
                    active-hours: "08:00-18:00"
                """);
        aiConfig.reload();
        assertFalse(aiConfig.isInActiveHours(LocalTime.of(7, 59)));
        assertTrue(aiConfig.isInActiveHours(LocalTime.of(8, 0)));
        assertTrue(aiConfig.isInActiveHours(LocalTime.of(17, 59)));
        assertFalse(aiConfig.isInActiveHours(LocalTime.of(18, 0)));

        // Timezone parsing aliases
        assertEquals(ZoneId.systemDefault(), AiConfig.parseZoneIdOrNull("System"));
        assertEquals(ZoneId.of("Asia/Ho_Chi_Minh"), AiConfig.parseZoneIdOrNull("Vietnam"));
        assertEquals(ZoneId.of("Asia/Ho_Chi_Minh"), AiConfig.parseZoneIdOrNull("VN"));
        assertEquals(ZoneId.of("+07:00"), AiConfig.parseZoneIdOrNull("+7"));
        assertEquals(ZoneId.of("-05:00"), AiConfig.parseZoneIdOrNull("-05:00"));
        assertEquals(ZoneId.of("GMT+7"), AiConfig.parseZoneIdOrNull("7"));
        assertNull(AiConfig.parseZoneIdOrNull("Not/A_Real_Zone"));
    }

    @Test
    @DisplayName("collectDiagnostics warns when API key is configured while mode is 'normal' and NEVER leaks the key")
    void testDiagnosticsWarnsNormalModeWithKeyAndNeverLeaksSecret() throws Exception {
        String fakeSecret = "SUPER_SECRET_DO_NOT_LEAK_987654321";
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "GEMINI"
                  api-key: "%s"
                  providers:
                    gemini:
                      model-name: "gemini-3.1-flash-lite"
                """.formatted(fakeSecret));

        rootConfig.set("chat-system.enable", true);
        rootConfig.set("chat-system.mode", "normal");
        configManager.reloadAllConfigs();

        AiConfig aiConfig = new AiConfig(plugin, configManager);
        List<String> warnings = aiConfig.collectDiagnostics();

        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("chat-system.mode: \"ai\""));
        for (String warning : warnings) {
            assertFalse(warning.contains(fakeSecret), "Diagnostic messages must NEVER leak API keys");
        }
    }

    @Test
    @DisplayName("collectDiagnostics catches missing API key, retired Gemini 1.5, invalid bot-name, invalid mode/provider/url/hours")
    void testDiagnosticsCatchesMisconfigurations() throws Exception {
        // 1. Active AI mode with retired Gemini 1.5 + placeholder key + invalid bot name + invalid timezone/hours
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "GEMINI"
                  api-key: "YOUR_API_KEY_HERE"
                  providers:
                    gemini:
                      model-name: "gemini-1.5-flash"
                  conditions:
                    time-zone: "Mars/Olympus"
                    active-hours: "not-a-range"
                  interaction-modes:
                    ai-help:
                      enabled: true
                      bot-name: "@FozmineBot"
                """);

        rootConfig.set("chat-system.enable", true);
        rootConfig.set("chat-system.mode", "ai");
        configManager.reloadAllConfigs();

        AiConfig aiConfig = new AiConfig(plugin, configManager);
        List<String> warnings = aiConfig.collectDiagnostics();

        assertTrue(warnings.stream().anyMatch(w -> w.contains("YOUR_API_KEY_HERE")), "Must warn on placeholder API key");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("gemini-1.5-flash")
                        && w.contains("gemini-3.1-flash-lite") && w.contains("gemini-3.8-flash")),
                "Must warn on retired Gemini 1.5 model with current model recommendations");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("@FozmineBot")), "Must warn on invalid helper bot name");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("Mars/Olympus")), "Must warn on invalid time-zone");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("not-a-range")), "Must warn on invalid active-hours");

        // 1b. Retired Gemini 2.0 model -> HTTP 404 retired warning
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "GEMINI"
                  api-key: "valid-test-token"
                  providers:
                    gemini:
                      model-name: "gemini-2.0-flash"
                  interaction-modes:
                    ai-help:
                      enabled: false
                """);
        aiConfig.reload();
        List<String> gemini20Warnings = aiConfig.collectDiagnostics();
        assertTrue(gemini20Warnings.stream().anyMatch(w -> w.contains("gemini-2.0-flash")
                        && w.contains("retired/deprecated")
                        && w.contains("gemini-3.1-flash-lite")
                        && w.contains("gemini-3.8-flash")),
                "Must warn on retired Gemini 2.0 model");

        // 1c. Legacy new-key Gemini 2.5 Flash model -> informational warning for newer API keys
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "GEMINI"
                  api-key: "valid-test-token"
                  providers:
                    gemini:
                      model-name: "gemini-2.5-flash"
                  interaction-modes:
                    ai-help:
                      enabled: false
                """);
        aiConfig.reload();
        List<String> gemini25Warnings = aiConfig.collectDiagnostics();
        assertTrue(gemini25Warnings.stream().anyMatch(w -> w.contains("gemini-2.5-flash")
                        && w.contains("newer Gemini API keys")
                        && w.contains("gemini-3.1-flash-lite")
                        && w.contains("gemini-3.8-flash")),
                "Must emit informational warning for gemini-2.5-flash");
        assertTrue(AiConfig.isRetiredGeminiModel("gemini-1.0-pro"));
        assertTrue(AiConfig.isRetiredGeminiModel("models/gemini-2.0-flash-lite"));
        assertTrue(AiConfig.isLegacyNewKeyGeminiModel("models/gemini-2.5-flash"));
        assertFalse(AiConfig.isLegacyNewKeyGeminiModel("gemini-3.1-flash-lite"));
        assertFalse(AiConfig.isRetiredGeminiModel("gemini-3.8-flash"));

        // 2. Unrecognized chat-system.mode
        rootConfig.set("chat-system.mode", "gemini");
        configManager.reloadAllConfigs();
        List<String> badModeWarnings = aiConfig.collectDiagnostics();
        assertTrue(badModeWarnings.stream().anyMatch(w -> w.contains("Unrecognized chat-system.mode='gemini'")));

        // 3. Unknown provider + invalid custom URL
        rootConfig.set("chat-system.mode", "ai");
        configManager.reloadAllConfigs();
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "CUSTOM"
                  api-key: ""
                  providers:
                    custom-local:
                      api-url: "not-a-valid-url"
                      model-name: ""
                  interaction-modes:
                    ai-help:
                      enabled: false
                """);
        aiConfig.reload();
        List<String> customWarnings = aiConfig.collectDiagnostics();
        assertTrue(customWarnings.stream().anyMatch(w -> w.contains("custom-local.api-url")));
        assertTrue(customWarnings.stream().anyMatch(w -> w.contains("custom-local.model-name")));

        // 4. Clean valid config -> 0 warnings (both gemini-3.1-flash-lite and gemini-3.8-flash)
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "GEMINI"
                  api-key: "valid-test-token"
                  providers:
                    gemini:
                      model-name: "gemini-3.1-flash-lite"
                  conditions:
                    time-zone: "System"
                    active-hours: "00:00-24:00"
                  interaction-modes:
                    ai-help:
                      enabled: true
                      bot-name: "FozmineBot"
                """);
        aiConfig.reload();
        assertTrue(aiConfig.collectDiagnostics().isEmpty(), "Valid gemini-3.1-flash-lite config should produce zero warnings");

        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "GEMINI"
                  api-key: "valid-test-token"
                  providers:
                    gemini:
                      model-name: "gemini-3.8-flash"
                  interaction-modes:
                    ai-help:
                      enabled: false
                """);
        aiConfig.reload();
        assertTrue(aiConfig.collectDiagnostics().isEmpty(), "Valid gemini-3.8-flash config should produce zero warnings");

        // 5. Provider aliases aligned with AiProviderService (GOOGLE, LMSTUDIO, VLLM, LOCAL)
        Files.writeString(aiConfigFile, """
                ai-settings:
                  model: "GOOGLE"
                  api-key: "valid-test-token"
                  providers:
                    gemini:
                      model-name: "gemini-2.5-flash-lite"
                  interaction-modes:
                    ai-help:
                      enabled: false
                """);
        aiConfig.reload();
        assertEquals("gemini-2.5-flash-lite", aiConfig.getActiveModelName());
        assertTrue(aiConfig.collectDiagnostics().isEmpty(), "GOOGLE alias must be recognized as Gemini");

        for (String localAlias : List.of("LOCAL", "LMSTUDIO", "VLLM", "OLLAMA", "CUSTOM-LOCAL")) {
            Files.writeString(aiConfigFile, """
                    ai-settings:
                      model: "%s"
                      api-key: ""
                      providers:
                        custom-local:
                          api-url: "http://localhost:11434/v1"
                          model-name: "llama3.2"
                      interaction-modes:
                        ai-help:
                          enabled: false
                    """.formatted(localAlias));
            aiConfig.reload();
            assertEquals("llama3.2", aiConfig.getActiveModelName(), "Alias " + localAlias + " must resolve custom model name");
            assertTrue(aiConfig.collectDiagnostics().isEmpty(), "Alias " + localAlias + " must produce zero warnings");
        }
    }
}
