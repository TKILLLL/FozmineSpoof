package org.phantam.fozminespoofcore.chat.ai;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class AiPersonalityManagerTest {

    @Test
    @DisplayName("Testing constructor loads pools, supports UUID + name lookups, live situations, and emits [AI-CONFIG] traces")
    void testTestingConstructorUuidLookupLiveSituationAndDebugTraces(@TempDir Path tempDir) {
        Logger logger = Logger.getLogger("AiPersonalityManagerTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        List<String> capturedLogs = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record != null && record.getMessage() != null) {
                    capturedLogs.add(record.getMessage());
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        logger.addHandler(handler);

        boolean prevDebug = DebugLogger.isDebugEnabled();
        DebugLogger.setDebugEnabled(true);
        try {
            AiPersonalityManager manager = new AiPersonalityManager(
                    tempDir.toFile(),
                    logger,
                    List.of("obsessive diamond hunter"),
                    List.of("never uses any capital letters")
            );

            assertEquals(1, manager.getPersonalities().size());
            assertEquals(1, manager.getSpeakingStyles().size());

            UUID botId = UUID.randomUUID();
            AiPersonalityManager.BotProfile assigned = manager.assignProfile(botId, "SteveBot");
            assertEquals("obsessive diamond hunter", assigned.personality());
            assertEquals("never uses any capital letters", assigned.speakingStyle());

            // Cross-lookup by UUID and by name returns identical assignment
            assertEquals(assigned, manager.getProfile(botId, "SteveBot"));
            assertEquals(assigned, manager.getProfile("SteveBot"));

            // Deterministic BehaviorTraitProfile
            BehaviorTraitProfile traitsByUuid = manager.getBehaviorTraitProfile(botId, "SteveBot");
            BehaviorTraitProfile traitsByName = manager.getBehaviorTraitProfile("SteveBot");
            assertEquals(traitsByUuid, traitsByName);
            assertTrue(traitsByUuid.gatherWeight() > 1.4);

            // Live situation supplier overrides static situation dynamically
            manager.setLiveSituationSupplier((id, name) ->
                    botId.equals(id) ? "mining deep_slate in overworld with diamond_pickaxe" : null);
            AiPersonalityManager.BotProfile live = manager.getProfile(botId, "SteveBot");
            assertEquals("mining deep_slate in overworld with diamond_pickaxe", live.currentSituation());
            assertEquals("obsessive diamond hunter", live.personality());

            // Even name-only lookup resolves linked UUID for live situation
            AiPersonalityManager.BotProfile liveByName = manager.getProfile("SteveBot");
            assertEquals("mining deep_slate in overworld with diamond_pickaxe", liveByName.currentSituation());

            // Remove by UUID cleans up both UUID and name caches
            manager.removeProfile(botId);
            manager.setLiveSituationSupplier(null);
            AiPersonalityManager.BotProfile reassigned = manager.getProfile(botId, "SteveBot");
            assertNotNull(reassigned);

            assertTrue(capturedLogs.stream().anyMatch(m -> m.contains("[AI-CONFIG]") && m.contains("loaded 1 personalities")),
                    "Expected [AI-CONFIG] reload trace, got: " + capturedLogs);
            assertTrue(capturedLogs.stream().anyMatch(m -> m.contains("[AI-CONFIG]") && m.contains("SteveBot")),
                    "Expected [AI-CONFIG] assignment trace, got: " + capturedLogs);
        } finally {
            DebugLogger.setDebugEnabled(prevDebug);
            logger.removeHandler(handler);
        }
    }

    @Test
    @DisplayName("Resource YAML files: ~200 entries each, no ALL-CAPS always directives, and language-adaptive styles")
    void testResourceYamlQualityAndLanguageAgnosticStyles() throws Exception {
        try (var pStream = getClass().getClassLoader().getResourceAsStream("chats/ai/personalities.yml");
             var sStream = getClass().getClassLoader().getResourceAsStream("chats/ai/speaking_styles.yml")) {
            assertNotNull(pStream, "personalities.yml resource must exist");
            assertNotNull(sStream, "speaking_styles.yml resource must exist");

            YamlConfiguration pYaml = YamlConfiguration.loadConfiguration(new InputStreamReader(pStream, StandardCharsets.UTF_8));
            YamlConfiguration sYaml = YamlConfiguration.loadConfiguration(new InputStreamReader(sStream, StandardCharsets.UTF_8));

            List<String> personalities = pYaml.getStringList("personalities");
            List<String> styles = sYaml.getStringList("speaking_styles");

            assertEquals(200, personalities.size());
            assertEquals(200, styles.size());

            for (String style : styles) {
                assertFalse(style.contains("ALL CAPS ALWAYS"), "Forbidden ALL CAPS directive found: " + style);
                assertFalse(style.contains("cAPITALizes"), "Robotic alternating caps directive found: " + style);
                assertFalse(style.contains("deadass"), "Hardcoded English slang leaked into speaking_styles.yml: " + style);
                assertFalse(style.contains("hte and taht"), "Hardcoded English typo leaked into speaking_styles.yml: " + style);
            }
        }
    }
}
