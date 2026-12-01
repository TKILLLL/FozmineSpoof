package org.phantam.fozminespoofcore.ai.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionRequest;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class AiBehaviorPromptBuilderTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Batch prompts include behavior-weights, anti-self-talk/anti-spam rules, and full bot persona/equipment/world/biome snapshots")
    void testBatchDecisionPromptIncludesPersonaWeightsAndAntiSelfTalk() throws Exception {
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                behavior-weights:
                  combat: 1.5
                  gather: 2.0
                  wander: 0.9
                  socialize: 0.4
                  flee: 1.2
                  idle: 0.8
                chat-integration:
                  allow-behavior-chat: true
                """);
        Logger logger = Logger.getLogger("PromptBuilderTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), logger, null);

        String sysPrompt = AiBehaviorPromptBuilder.buildBatchDecisionSystemPrompt(config);
        assertTrue(sysPrompt.contains("combat=1.50"));
        assertTrue(sysPrompt.contains("gather=2.00"));
        assertTrue(sysPrompt.contains("botName"));
        assertTrue(sysPrompt.contains("personality"));
        assertTrue(sysPrompt.contains("speakingStyle"));
        assertTrue(sysPrompt.contains("equipmentSummary"));
        assertTrue(sysPrompt.contains("ANTI-SELF-TALK"));
        assertTrue(sysPrompt.contains("NEVER reply to"));

        BatchDecisionRequest.BotSnapshot bot = new BatchDecisionRequest.BotSnapshot(
                "bot-1",
                "MinerAlex",
                "quiet dwarven miner",
                "short lowercase messages",
                "hand=IRON_PICKAXE, armor=IRON_CHESTPLATE",
                StrategicState.MINE,
                ReflexState.NONE,
                "PERIODIC_REFRESH",
                new ContextVector(0.95, 0.85, 0.5, 0.5, false, ContextVector.HeldItemCategory.TOOL),
                "world_nether",
                12.5, 48.0, -33.2,
                "NETHER_WASTES",
                "Piglin",
                "MinerAlex: found quartz | Steve: nice!"
        );
        BatchDecisionRequest request = new BatchDecisionRequest(
                ServerBehaviorProfile.coldStartDefault(), 420L, "NIGHT", List.of(bot)
        );
        String userPrompt = AiBehaviorPromptBuilder.buildBatchDecisionUserPrompt(request);

        assertTrue(userPrompt.contains("\"botName\":\"MinerAlex\""));
        assertTrue(userPrompt.contains("\"personality\":\"quiet dwarven miner\""));
        assertTrue(userPrompt.contains("\"speakingStyle\":\"short lowercase messages\""));
        assertTrue(userPrompt.contains("\"equipmentSummary\":\"hand=IRON_PICKAXE, armor=IRON_CHESTPLATE\""));
        assertTrue(userPrompt.contains("\"world\":\"world_nether\""));
        assertTrue(userPrompt.contains("\"biome\":\"NETHER_WASTES\""));
        BatchDecisionRequest roundTrip = BatchDecisionRequest.fromJson(userPrompt);
        assertEquals(1, roundTrip.bots().size());
        assertEquals("MinerAlex", roundTrip.bots().get(0).botName());
    }

    @Test
    @DisplayName("Batch system prompt explicitly forbids CHAT when allow-behavior-chat is false and profile prompt respects batch limits")
    void testChatDisabledPromptAndProfileSynthesisPrompt() throws Exception {
        Files.writeString(tempDir.resolve("ai-config.yml"), """
                enabled: true
                chat-integration:
                  allow-behavior-chat: false
                learning:
                  max-chat-samples-per-batch: 1
                  max-command-samples-per-batch: 1
                """);
        Logger logger = Logger.getLogger("PromptBuilderTest2-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        AiBehaviorConfig config = new AiBehaviorConfig(tempDir.toFile(), logger, null);

        String sysPrompt = AiBehaviorPromptBuilder.buildBatchDecisionSystemPrompt(config);
        assertTrue(sysPrompt.contains("CHAT DISABLED"));
        assertTrue(sysPrompt.contains("NEVER select state \"CHAT\""));

        BehaviorSummarySnapshot snap = new BehaviorSummarySnapshot(
                200, 150, 0.4, 0.5, 0.3, 15.0, 5, 0.25, 3,
                Map.of("WANDER", 100),
                Map.of("/spawn", 20, "/home", 10),
                List.of("msg1", "msg2", "msg3")
        );
        String userJson = AiBehaviorPromptBuilder.buildProfileSynthesisUserPrompt(
                ServerBehaviorProfile.coldStartDefault(), snap, config
        );
        JsonObject parsed = JsonParser.parseString(userJson).getAsJsonObject();
        JsonObject observed = parsed.getAsJsonObject("observed_summary");
        assertEquals(1, observed.getAsJsonObject("command_counts").size());
        assertEquals(1, observed.getAsJsonArray("recent_chat_samples").size());
    }

    @Test
    @DisplayName("Outbound batch user prompt uses compact botId, omits empty fields, and schemas cover all states/fields")
    void testCompactBotIdsAndResponseSchemas() {
        String sysPrompt = AiBehaviorPromptBuilder.buildBatchDecisionSystemPrompt(null);
        assertTrue(sysPrompt.contains("max 5 short words"));
        assertTrue(sysPrompt.contains("no newlines"));

        UUID uuid1 = UUID.randomUUID();
        UUID uuid2 = UUID.randomUUID();
        ContextVector ctx = new ContextVector(1.0, 1.0, 1.0, 0.0, false, ContextVector.HeldItemCategory.EMPTY);
        BatchDecisionRequest.BotSnapshot namedBot = new BatchDecisionRequest.BotSnapshot(
                uuid1.toString(), "OakBot", "", "", "",
                StrategicState.IDLE, ReflexState.NONE, "", ctx, "world", 1.234, 64.0, -2.567, "", "", ""
        );
        BatchDecisionRequest.BotSnapshot unnamedBot = new BatchDecisionRequest.BotSnapshot(
                uuid2.toString(), "", "", "", "",
                StrategicState.WANDER, ReflexState.NONE, "", ctx, "world", 0.0, 64.0, 0.0, "", "", ""
        );
        String userPrompt = AiBehaviorPromptBuilder.buildBatchDecisionUserPrompt(
                new BatchDecisionRequest(ServerBehaviorProfile.coldStartDefault(), 10L, "DAY", List.of(namedBot, unnamedBot))
        );

        assertFalse(userPrompt.contains(uuid1.toString()));
        assertFalse(userPrompt.contains(uuid2.toString()));
        assertTrue(userPrompt.contains("\"botId\":\"OakBot\""));
        assertTrue(userPrompt.contains("\"botId\":\"b2\""));
        assertFalse(userPrompt.contains("\"personality\""));
        assertFalse(userPrompt.contains("\"activeReflex\""));
        assertFalse(userPrompt.contains("\"recentChatSnippet\""));

        JsonObject batchSchema = AiBehaviorPromptBuilder.buildBatchDecisionResponseSchema();
        assertEquals("OBJECT", batchSchema.get("type").getAsString());
        JsonObject itemProps = batchSchema.getAsJsonObject("properties")
                .getAsJsonObject("decisions")
                .getAsJsonObject("items")
                .getAsJsonObject("properties");
        assertEquals(StrategicState.values().length, itemProps.getAsJsonObject("state").getAsJsonArray("enum").size());

        JsonObject profileSchema = AiBehaviorPromptBuilder.buildProfileSynthesisResponseSchema();
        assertEquals(9, profileSchema.getAsJsonObject("properties").size());
        assertEquals(9, profileSchema.getAsJsonArray("required").size());
    }
}
