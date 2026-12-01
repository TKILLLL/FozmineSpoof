package org.phantam.fozminespoofcore.ai.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiBehaviorConfigTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        DebugLogger.setDebugEnabled(false);
    }

    private Logger newSilentLogger() {
        Logger logger = Logger.getLogger("AiBehaviorConfigTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        return logger;
    }

    private AiConfig createFallbackAiConfig(String chatProvider, String chatApiKey) throws Exception {
        Files.writeString(tempDir.resolve("messages.yml"), "system:\n  prefix: \"&7[FozmineSpoof] \"\n");
        Path chatsDir = tempDir.resolve("chats");
        Files.createDirectories(chatsDir);
        Files.writeString(chatsDir.resolve("ai-chat-bot.yml"), """
                ai-settings:
                  model: "%s"
                  api-key: "%s"
                  providers:
                    gpt:
                      model-name: "gpt-4o-mini"
                    gemini:
                      model-name: "gemini-3.1-flash-lite"
                    custom-local:
                      api-url: "http://localhost:11434/v1"
                      model-name: "llama3.2"
                """.formatted(chatProvider, chatApiKey));

        YamlConfiguration root = new YamlConfiguration();
        root.set("chat-system.enable", true);
        root.set("chat-system.mode", "ai");

        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(newSilentLogger());
        when(plugin.getConfig()).thenReturn(root);

        ConfigManager configManager = new ConfigManager(plugin);
        return new AiConfig(plugin, configManager);
    }

    @Test
    @DisplayName("Bundled ai-config.yml resource defaults load with enabled=false and all documented sections")
    void testBundledResourceDefaults() throws Exception {
        Path configFile = tempDir.resolve("ai-config.yml");
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("ai-config.yml")) {
            assertNotNull(in, "Bundled ai-config.yml resource must exist on classpath");
            Files.copy(in, configFile);
        }

        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), newSilentLogger());

        assertFalse(config.isEnabled());
        assertEquals("ai-config.yml", config.getActiveSourceName());
        assertFalse(config.isLoadedFromLegacyFile());
        assertEquals("GEMINI", config.getProvider());
        assertEquals("GEMINI", config.getEffectiveProvider());
        assertEquals("YOUR_API_KEY_HERE", config.getApiKey());
        assertFalse(config.hasConfiguredApiKey());
        assertEquals("gemini-2.5-flash-lite", config.getModel());
        assertEquals(15, config.getTimeoutSeconds());
        assertEquals(2048, config.getMaxTokens());
        assertEquals(0.45, config.getTemperature(), 1e-6);
        assertEquals(12, config.getGlobalMaxRequestsPerMinute());
        assertEquals(12, config.getMaxRequestsPerMinute());
        assertEquals(2, config.getMaxConcurrentRequests());
        assertEquals(12, config.getMaxQueuedRequests());
        assertEquals(3, config.getPlayerBurstCapacity());
        assertEquals(4, config.getPlayerRefillPerMinute());

        // worlds
        assertTrue(config.isAutoDistribute());
        assertEquals(List.of("botworld", "world_the_end"), config.getWorldBlacklist());
        assertTrue(config.getActiveWorlds().isEmpty());
        assertTrue(config.isRequireLoadedChunks());
        assertTrue(config.isStayInsideLoadedChunks());
        assertTrue(config.isPreferNearRealPlayers());
        assertEquals(24, config.getMinPlayerDistance());
        assertEquals(110, config.getMaxPlayerDistance());
        assertEquals(2, config.getPlacementBatchSize());
        assertEquals(20, config.getPlacementBatchIntervalTicks());
        assertEquals(8, config.getMaxLocationProbesPerTick());
        assertEquals(18.0, config.getMinTpsThreshold(), 1e-6);
        assertFalse(config.isRebalanceOnReload());

        // survival
        assertFalse(config.isGodMode());
        assertTrue(config.isExcludeHelperBot());
        assertTrue(config.isEnableHunger());
        assertTrue(config.isEnableFallDamage());
        assertTrue(config.isEnableMobTargeting());
        assertTrue(config.isAutoRespawnOnDeath());
        assertEquals("4-9", config.getRespawnDelaySeconds());

        // equipment
        assertTrue(config.isAutoEquipArmor());
        assertTrue(config.isAutoEquipOffhandShield());
        assertTrue(config.isAutoSelectWeapon());
        assertTrue(config.isAutoSelectTool());
        assertTrue(config.isAutoSelectFood());
        assertEquals(40, config.getArmorCheckIntervalTicks());
        assertEquals(10, config.getMinSlotSwitchCooldownTicks());

        // behavior-weights
        assertEquals(1.0, config.getCombatWeight(), 1e-6);
        assertEquals(1.0, config.getGatherWeight(), 1e-6);
        assertEquals(1.2, config.getWanderWeight(), 1e-6);
        assertEquals(0.8, config.getSocializeWeight(), 1e-6);
        assertEquals(1.0, config.getFleeWeight(), 1e-6);
        assertEquals(1.0, config.getIdleWeight(), 1e-6);
        assertEquals(1.2, config.getBehaviorWeight(StrategicState.WANDER), 1e-6);
        assertEquals(1.0, config.getBehaviorWeight(StrategicState.BUILD), 1e-6);

        // chat-integration
        assertTrue(config.isAllowBehaviorChat());
        assertTrue(config.isAllowChat());
        assertTrue(config.isDelegateToChatEngine());
        assertEquals(0.12, config.getBehaviorChatChance(), 1e-6);
        assertEquals(25, config.getMinGlobalChatGapSeconds());
        assertEquals(90, config.getPerBotChatCooldownSeconds());

        // collector, learning, dispatcher, executor
        assertTrue(config.isCollectorEnabled());
        assertEquals(2, config.getSampleIntervalTicks());
        assertEquals(3000L, config.getAfkThresholdMs());
        assertEquals(200, config.getMaxPingMs());
        assertEquals(8000, config.getBankCapacity());
        assertEquals(15, config.getMotionClipTicks());
        assertEquals(60, config.getFlushIntervalSeconds());
        assertEquals("data", config.getDataDirectory());
        assertEquals(tempDir.resolve("data").normalize(), config.resolveDataDirectory());

        assertTrue(config.isLearningEnabled());
        assertEquals(240, config.getLearningIntervalSeconds());
        assertEquals(150, config.getMinNewSamples());
        assertEquals(40, config.getMaxChatSamplesPerBatch());
        assertEquals(30, config.getMaxCommandSamplesPerBatch());

        assertTrue(config.isDispatcherEnabled());
        assertEquals(20, config.getDispatcherFlushIntervalTicks());
        assertEquals(6, config.getMaxBotsPerBatch());
        assertEquals(100, config.getMinDecisionCooldownTicks());
        assertEquals(400, config.getPeriodicRefreshTicks());
        assertTrue(config.isColdStartFallbackEnabled());

        assertEquals(1, config.getReflexIntervalTicks());
        assertEquals(15.0, config.getMaxYawStepDegrees(), 1e-6);
        assertEquals(10.0, config.getMaxPitchStepDegrees(), 1e-6);
        assertEquals(0.215, config.getWalkSpeedBlocksPerTick(), 1e-6);
        assertEquals(0.28, config.getSprintSpeedBlocksPerTick(), 1e-6);
        assertFalse(config.isAllowBlockBreak());
        assertTrue(config.isAllowBlockPlace());
        assertTrue(config.isAllowCombatDamage());
        assertFalse(config.isAllowCommands());
        assertEquals(List.of("/spawn", "/is", "/home"), config.getAllowedCommands());
        assertTrue(config.isAvoidBotworldGravity());

        // planning
        assertTrue(config.isPlanningEnabled());
        assertTrue(config.isProactiveAutonomy());
        assertEquals(3, config.getSequenceMinSteps());
        assertEquals(6, config.getSequenceMaxSteps());
        assertEquals("45-150", config.getSequenceDurationSeconds());
        assertEquals(45.0, config.getSequenceDurationRange().getMin(), 1e-6);
        assertEquals(150.0, config.getSequenceDurationRange().getMax(), 1e-6);
        assertEquals(12, config.getMemoryLogSize());
        assertTrue(config.isAllowBuilding());
        assertTrue(config.isAllowSurvivalCrafting());
        assertEquals(14, config.getBuildPlaceIntervalTicks());
        assertEquals(20, config.getResourceScanRadius());

        assertTrue(config.collectDiagnostics().isEmpty());
    }

    @Test
    @DisplayName("Falls back to legacy ai-behavior.yml with migration warning when ai-config.yml is absent")
    void testLegacyAiBehaviorFallbackWithMigrationWarning() throws Exception {
        Files.writeString(tempDir.resolve("ai-behavior.yml"), """
                enabled: true
                api:
                  provider: "OPENAI"
                  api-key: "sk-legacy-behavior-key"
                  max-requests-per-minute: 22
                executor:
                  allow-chat: false
                  active-worlds:
                    - "survival"
                """);

        List<LogRecord> records = new ArrayList<>();
        Logger logger = newSilentLogger();
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        });

        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), logger);
        assertTrue(config.isLoadedFromLegacyFile());
        assertEquals("ai-behavior.yml", config.getActiveSourceName());
        assertTrue(config.isEnabled());
        assertEquals("OPENAI", config.getEffectiveProvider());
        assertEquals("sk-legacy-behavior-key", config.getEffectiveApiKey());
        assertEquals(22, config.getGlobalMaxRequestsPerMinute());
        assertFalse(config.isAllowBehaviorChat());
        assertEquals(List.of("survival"), config.getActiveWorlds());
        assertTrue(records.stream().anyMatch(r -> r.getLevel() == Level.WARNING
                && r.getMessage().contains("ai-behavior.yml")
                && r.getMessage().contains("ai-config.yml")));
    }

    @Test
    @DisplayName("Clamps bank-capacity [5000,10000], motion-clip-ticks [10,20], and flush-interval-ticks [10,20]")
    void testClampingBounds() throws Exception {
        Path configFile = tempDir.resolve("ai-config.yml");
        Files.writeString(configFile, """
                enabled: true
                collector:
                  bank-capacity: 1200
                  motion-clip-ticks: 4
                  data-directory: "behavior/snapshots"
                dispatcher:
                  flush-interval-ticks: 99
                """);

        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), newSilentLogger(), null);
        assertEquals(5000, config.getBankCapacity());
        assertEquals(10, config.getMotionClipTicks());
        assertEquals(20, config.getDispatcherFlushIntervalTicks());
        assertEquals(tempDir.resolve("behavior/snapshots").normalize(), config.resolveDataDirectory());

        Files.writeString(configFile, """
                enabled: true
                collector:
                  bank-capacity: 50000
                  motion-clip-ticks: 50
                dispatcher:
                  flush-interval-ticks: 2
                planning:
                  sequence-min-steps: 0
                  sequence-max-steps: 0
                  memory-log-size: -5
                  build-place-interval-ticks: 0
                  resource-scan-radius: 1
                """);
        config.reload();
        assertEquals(10000, config.getBankCapacity());
        assertEquals(20, config.getMotionClipTicks());
        assertEquals(10, config.getDispatcherFlushIntervalTicks());
        assertEquals(1, config.getSequenceMinSteps());
        assertEquals(1, config.getSequenceMaxSteps());
        assertEquals(1, config.getMemoryLogSize());
        assertEquals(1, config.getBuildPlaceIntervalTicks());
        assertEquals(4, config.getResourceScanRadius());
    }

    @Test
    @DisplayName("Credential inheritance falls back to AiConfig when blank/placeholder and respects inherit flag")
    void testCredentialInheritanceAndProviderResolution() throws Exception {
        AiConfig fallback = createFallbackAiConfig("GPT", "sk-inherited-secret-12345");
        Path configFile = tempDir.resolve("ai-config.yml");

        Files.writeString(configFile, """
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "YOUR_API_KEY_HERE"
                  inherit-chat-ai-credentials: true
                """);
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), newSilentLogger(), fallback);
        assertTrue(config.hasConfiguredApiKey());
        assertEquals("sk-inherited-secret-12345", config.getEffectiveApiKey());
        assertEquals("OPENAI", config.getEffectiveProvider());
        assertEquals("gpt-4o-mini", config.getEffectiveModel());
        assertTrue(config.collectDiagnostics().isEmpty());

        Files.writeString(configFile, """
                enabled: true
                api:
                  provider: "GROQ"
                  api-key: "gsk_direct-secret-999"
                  inherit-chat-ai-credentials: true
                """);
        config.reload();
        assertEquals("gsk_direct-secret-999", config.getEffectiveApiKey());
        assertEquals("GROQ", config.getEffectiveProvider());

        Files.writeString(configFile, """
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: ""
                  inherit-chat-ai-credentials: false
                """);
        config.reload();
        assertFalse(config.hasConfiguredApiKey());
        assertEquals("", config.getEffectiveApiKey());
        assertEquals("GEMINI", config.getEffectiveProvider());
        assertFalse(config.collectDiagnostics().isEmpty());
    }

    @Test
    @DisplayName("collectDiagnostics catches misconfigurations and NEVER leaks API keys")
    void testDiagnosticsNeverLeaksApiKeys() throws Exception {
        String ownSecret = "AIzaOwnSuperSecretKeyDoNotLeak";
        String inheritedSecret = "sk-InheritedSecretDoNotLeak";
        AiConfig fallback = createFallbackAiConfig("GPT", inheritedSecret);
        Path configFile = tempDir.resolve("ai-config.yml");

        Files.writeString(configFile, """
                enabled: false
                api:
                  provider: "GEMINI"
                  api-key: "%s"
                """.formatted(ownSecret));

        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), newSilentLogger(), fallback);
        List<String> disabledWarnings = config.collectDiagnostics();
        assertEquals(1, disabledWarnings.size());
        for (String warning : disabledWarnings) {
            assertFalse(warning.contains(ownSecret));
            assertFalse(warning.contains(inheritedSecret));
        }

        Files.writeString(configFile, """
                enabled: true
                api:
                  provider: "CUSTOM"
                  api-key: "%s"
                  endpoint: "not-a-uri"
                  model: ""
                """.formatted(ownSecret));
        config.reload();
        List<String> customWarnings = config.collectDiagnostics();
        assertEquals(2, customWarnings.size());
        for (String warning : customWarnings) {
            assertFalse(warning.contains(ownSecret));
            assertFalse(warning.contains(inheritedSecret));
        }
    }

    @Test
    @DisplayName("Plugin constructor calls saveResource(ai-config.yml) when neither ai-config.yml nor ai-behavior.yml exists")
    void testPluginConstructorSavesDefaultResource() {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(newSilentLogger());

        new AiBehaviorConfig(plugin);
        verify(plugin, times(1)).saveResource("ai-config.yml", false);
    }

    @Test
    @DisplayName("Reload debug trace never logs apiKey or raw AQ./sk- secrets and loads survival.exclude-helper-bot")
    void testReloadTraceNeverLogsRawApiKeyAndParsesExcludeHelperBot() throws Exception {
        String aqSecret = "AQ.Ab8RN6SuperSecretKeyValue_12345";
        Path configFile = tempDir.resolve("ai-config.yml");
        Files.writeString(configFile, """
                enabled: true
                api:
                  provider: "GEMINI"
                  api-key: "%s"
                survival:
                  exclude-helper-bot: false
                """.formatted(aqSecret));

        List<LogRecord> records = new ArrayList<>();
        Logger logger = newSilentLogger();
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        });

        DebugLogger.setDebugEnabled(true);
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), logger, null);

        assertFalse(config.isExcludeHelperBot());
        assertEquals(aqSecret, config.getEffectiveApiKey());
        List<String> configLogs = records.stream()
                .map(LogRecord::getMessage)
                .filter(m -> m != null && m.contains("[AI-CONFIG]"))
                .toList();
        assertFalse(configLogs.isEmpty(), "Debug trace should emit [AI-CONFIG] on load/reload");
        for (String line : configLogs) {
            assertTrue(line.contains("hasKey=true"), "Trace must keep hasKey=true");
            assertFalse(line.contains("apiKey="), "Trace must not include apiKey= field");
            assertFalse(line.contains(aqSecret), "Trace must never expose raw AQ. key");
        }
    }
}
