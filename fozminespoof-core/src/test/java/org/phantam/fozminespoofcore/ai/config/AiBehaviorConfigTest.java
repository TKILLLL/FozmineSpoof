package org.phantam.fozminespoofcore.ai.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiBehaviorConfigTest {

    @TempDir
    Path tempDir;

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
    @DisplayName("Bundled ai-behavior.yml resource defaults load with enabled=false and all documented values")
    void testBundledResourceDefaults() throws Exception {
        Path configFile = tempDir.resolve("ai-behavior.yml");
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("ai-behavior.yml")) {
            assertNotNull(in, "Bundled ai-behavior.yml resource must exist on classpath");
            Files.copy(in, configFile);
        }

        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), newSilentLogger(), null);

        assertFalse(config.isEnabled());
        assertEquals("GEMINI", config.getProvider());
        assertEquals("GEMINI", config.getEffectiveProvider());
        assertEquals("", config.getApiKey());
        assertFalse(config.hasConfiguredApiKey());
        assertTrue(config.isInheritChatAiCredentials());
        assertEquals(15, config.getTimeoutSeconds());
        assertEquals(1024, config.getMaxTokens());
        assertEquals(0.3, config.getTemperature(), 1e-6);
        assertEquals(15, config.getMaxRequestsPerMinute());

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
        assertEquals(180, config.getLearningIntervalSeconds());
        assertEquals(150, config.getMinNewSamples());
        assertEquals(40, config.getMaxChatSamplesPerBatch());
        assertEquals(30, config.getMaxCommandSamplesPerBatch());

        assertTrue(config.isDispatcherEnabled());
        assertEquals(15, config.getDispatcherFlushIntervalTicks());
        assertEquals(16, config.getMaxBotsPerBatch());
        assertEquals(40, config.getMinDecisionCooldownTicks());
        assertEquals(200, config.getPeriodicRefreshTicks());
        assertTrue(config.isColdStartFallbackEnabled());

        assertEquals(1, config.getReflexIntervalTicks());
        assertEquals(18.0, config.getMaxYawStepDegrees(), 1e-6);
        assertEquals(12.0, config.getMaxPitchStepDegrees(), 1e-6);
        assertEquals(0.215, config.getWalkSpeedBlocksPerTick(), 1e-6);
        assertEquals(0.28, config.getSprintSpeedBlocksPerTick(), 1e-6);
        assertFalse(config.isAllowBlockBreak());
        assertTrue(config.isAllowCombatDamage());
        assertTrue(config.isAllowChat());
        assertFalse(config.isAllowCommands());
        assertEquals(List.of("/spawn", "/is", "/home"), config.getAllowedCommands());
        assertTrue(config.isAvoidBotworldGravity());
        assertTrue(config.getActiveWorlds().isEmpty());
        assertTrue(config.collectDiagnostics().isEmpty());
    }

    @Test
    @DisplayName("Clamps bank-capacity [5000,10000], motion-clip-ticks [10,20], and flush-interval-ticks [10,20]")
    void testClampingBounds() throws Exception {
        Path configFile = tempDir.resolve("ai-behavior.yml");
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
                """);
        config.reload();
        assertEquals(10000, config.getBankCapacity());
        assertEquals(20, config.getMotionClipTicks());
        assertEquals(10, config.getDispatcherFlushIntervalTicks());
    }

    @Test
    @DisplayName("Credential inheritance falls back to AiConfig when blank/placeholder and respects inherit flag")
    void testCredentialInheritanceAndProviderResolution() throws Exception {
        AiConfig fallback = createFallbackAiConfig("GPT", "sk-inherited-secret-12345");
        Path configFile = tempDir.resolve("ai-behavior.yml");

        // 1. Blank/placeholder key + inherit=true -> inherits key and provider from AiConfig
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

        // 2. Direct key overrides fallback
        Files.writeString(configFile, """
                enabled: true
                api:
                  provider: "GROQ"
                  api-key: "gsk-direct-secret-999"
                  inherit-chat-ai-credentials: true
                """);
        config.reload();
        assertEquals("gsk-direct-secret-999", config.getEffectiveApiKey());
        assertEquals("GROQ", config.getEffectiveProvider());

        // 3. inherit=false ignores fallback key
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
        Path configFile = tempDir.resolve("ai-behavior.yml");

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
    @DisplayName("Plugin constructor calls saveResource when ai-behavior.yml is absent")
    void testPluginConstructorSavesDefaultResource() throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(newSilentLogger());

        new AiBehaviorConfig(plugin, null);
        verify(plugin, times(1)).saveResource("ai-behavior.yml", false);
    }
}
